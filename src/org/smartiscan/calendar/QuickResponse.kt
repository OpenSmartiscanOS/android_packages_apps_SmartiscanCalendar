package org.smartiscan.calendar

import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.CalendarContract.Attendees as A
import android.provider.CalendarContract.Events as E
import android.util.Patterns
import android.widget.Toast

/** Read the current guest list on the calendar worker. No addresses go in a notification. */
class QuickResponse private constructor(
    private val title: String, private val to: List<String>, private val cc: List<String>
) {
    fun draft(text: String?): Intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).apply {
        putExtra(Intent.EXTRA_EMAIL, to.toTypedArray())
        if (cc.isNotEmpty()) putExtra(Intent.EXTRA_CC, cc.toTypedArray())
        putExtra(Intent.EXTRA_SUBJECT, title)
        if (text != null) putExtra(Intent.EXTRA_TEXT, text)
    }

    companion object {
        fun load(context: Context, id: Long): QuickResponse? {
            if (id <= 0 || !context.canRead()) return null
            val resolver = context.contentResolver
            val event = resolver.query(ContentUris.withAppendedId(E.CONTENT_URI, id),
                arrayOf(E.TITLE, E.OWNER_ACCOUNT, E.ACCOUNT_NAME, E.DELETED), null, null, null)?.use {
                if (!it.moveToFirst() || it.getInt(3) != 0) return null
                val title = it.getString(0).orEmpty().lineSequence().first().take(512)
                title to listOfNotNull(it.getString(1), it.getString(2))
            } ?: return null
            val to = linkedMapOf<String, String>()
            val cc = linkedMapOf<String, String>()
            resolver.query(A.CONTENT_URI, arrayOf(A.ATTENDEE_EMAIL, A.ATTENDEE_STATUS),
                A.EVENT_ID + "=?", arrayOf(id.toString()), A.ATTENDEE_EMAIL + " ASC")?.use {
                while (it.moveToNext()) {
                    val address = it.getString(0)?.trim() ?: continue
                    if (address.length > 254 || !Patterns.EMAIL_ADDRESS.matcher(address).matches() ||
                        event.second.any { owner -> address.equals(owner, true) }) continue
                    val key = address.lowercase()
                    if (it.getInt(1) == A.ATTENDEE_STATUS_DECLINED) {
                        if (key !in to) cc[key] = address
                    } else {
                        cc.remove(key)
                        to[key] = address
                    }
                    if (to.size + cc.size > 100) return null
                }
            }
            if (to.isEmpty() && cc.isEmpty()) return null
            return QuickResponse(event.first, to.values.toList(), cc.values.toList())
        }
    }
}

/** Private notification target. The user chooses a response and confirms it in their mail app. */
class QuickResponseActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val event = intent.data?.lastPathSegment?.toLongOrNull() ?: return finish()
        val choices = arrayOf("我会迟到几分钟。", "我大概再过 10 分钟就可以到了。", "先开始，不用等我。",
            "抱歉，我赶不上了，我们另约时间吧。", "自己写邮件...")
        AlertDialog.Builder(this).setTitle("选择快速回复").setItems(choices) { _, index ->
            val text = choices[index].takeUnless { index == choices.lastIndex }
            CalendarApp.worker.execute {
                val response = runCatching { QuickResponse.load(this, event) }.getOrNull()
                mainExecutor.execute {
                    if (isDestroyed || isFinishing) return@execute
                    if (!getSystemService(KeyguardManager::class.java).isDeviceLocked) {
                        if (response == null) {
                            Toast.makeText(this, "没有可回复的参加者", Toast.LENGTH_SHORT).show()
                        } else try {
                            startActivity(response.draft(text))
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(this, "找不到电子邮件应用", Toast.LENGTH_SHORT).show()
                        }
                    }
                    finish()
                }
            }
        }.setOnCancelListener { finish() }.show()
    }
}
