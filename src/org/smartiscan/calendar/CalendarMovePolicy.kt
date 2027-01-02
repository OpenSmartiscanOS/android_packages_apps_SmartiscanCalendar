package org.smartiscan.calendar

/** Sync identifiers belong to an account. LOCAL calendars have no remote sync owner. */
object CalendarMovePolicy {
    fun preservesEventId(sourceName:String,sourceType:String,targetName:String,targetType:String) =
        (sourceType=="LOCAL" && targetType=="LOCAL") || (sourceName==targetName && sourceType==targetType)

    fun reminderMethod(method:Int,targetLocal:Boolean):Int =
        if(method==0 || method==1) { if(targetLocal) 0 else 1 } else method

    /** Only the selected occurrence leaves a series when [instanceBegin] is present. */
    fun markChanges(values:Map<String,*>,sourceCalendar:Long,targetCalendar:Long,ids:Map<Long,Long>,instanceBegin:Long?=null):Map<String,Boolean?> {
        val changes=linkedMapOf<String,Boolean?>()
        for((key,value) in values) {
            if(value !is Boolean) continue
            val parts=key.split('/')
            if(parts.size !in 3..4 || parts[0] !in setOf("star","done") || parts[1].toLongOrNull()!=sourceCalendar) continue
            val oldId=parts[2].toLongOrNull() ?: continue
            val newId=ids[oldId] ?: continue
            if(parts.size==4 && parts[3].toLongOrNull()==null) continue
            if(instanceBegin!=null && (parts.size!=4 || parts[3].toLongOrNull()!=instanceBegin)) continue
            val suffix=if(instanceBegin==null && parts.size==4) "/"+parts[3] else ""
            val target=parts[0]+"/"+targetCalendar+"/"+newId+suffix
            if(target==key) continue
            changes[key]=null
            changes[target]=value
        }
        return changes
    }
    fun removedMarkKeys(values:Map<String,*>,calendar:Long,ids:Set<Long>):Set<String> = values.keys.filter { key ->
        val parts=key.split('/')
        parts.size in 3..4 && parts[0] in setOf("star","done") && parts[1].toLongOrNull()==calendar &&
            parts[2].toLongOrNull() in ids && (parts.size==3 || parts[3].toLongOrNull()!=null)
    }.toSet()

}
