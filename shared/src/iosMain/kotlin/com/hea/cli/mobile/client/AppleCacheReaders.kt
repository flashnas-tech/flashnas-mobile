@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlin.experimental.ExperimentalNativeApi::class)
package com.hea.cli.mobile.client

import platform.Foundation.NSLock
import kotlin.native.ref.createCleaner

/** Native URLs/decoders must hold this lease for as long as they can open the file. */
internal object AppleCacheReaders {
    private val lock=NSLock()
    private val counts=mutableMapOf<String,Int>()
    fun acquire(path:String): AppleCacheLease {lock.lock();try {counts[path]=(counts[path] ?: 0)+1}finally {lock.unlock()};return AppleCacheLease(path)}
    fun active(path:String):Boolean {lock.lock();try{return (counts[path] ?: 0)>0}finally{lock.unlock()}}
    fun release(path:String) {lock.lock();try{val n=(counts[path] ?: 1)-1;if(n<=0)counts.remove(path) else counts[path]=n}finally{lock.unlock()}}
}
internal class AppleCacheLease(path:String) {
    private class State(val path:String) {val lock=NSLock();var closed=false;fun close(){lock.lock();try{if(!closed){closed=true;AppleCacheReaders.release(path)}}finally{lock.unlock()}}}
    private val state=State(path)
    private val cleaner=createCleaner(state){it.close()}
    fun close()=state.close()
}
