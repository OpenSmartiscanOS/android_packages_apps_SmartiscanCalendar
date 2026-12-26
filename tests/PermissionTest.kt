package org.smartiscan.calendar.tests

class PermissionRunner : android.test.InstrumentationTestRunner()

class PermissionTest : android.test.InstrumentationTestCase() {
    fun testUnprivilegedRead() {
        val context = instrumentation.targetContext
        assertEquals("org.smartiscan.calendar.tests",context.packageName)
        val uri = android.net.Uri.parse("content://org.smartiscan.calendar.holidays/julianday/2461042")
        try {
            context.contentResolver.query(uri,null,null,null,null)?.close()
            fail("missing signature permission was not enforced")
        } catch (e: SecurityException) {
            assertTrue(e.message.orEmpty().contains("READ_HOLIDAYS"))
        }
    }
}
