package com.hea.cli.mobile.media

/** Byte ranges in a single downloaded object. No platform APIs or whole-file allocation. */
data class MotionPhotoSplit(val imageBytes: Long, val videoOffset: Long, val videoBytes: Long, val heic: Boolean)

/** JPEG EOI + validated ISO movie, or HEIC top-level mpvd. Reads are bounded to 64 KiB. */
fun inspectMotionPhoto(size: Long, read: (Long, Int) -> ByteArray): MotionPhotoSplit? {
    fun bytes(at: Long, count: Int): ByteArray {
        require(at >= 0 && count >= 0 && count <= 65536 && at <= size && count <= size - at)
        return read(at,count).also { require(it.size == count) }
    }
    fun uint(b: ByteArray, at: Int, count: Int): Long {
        var v=0L
        repeat(count) { require(v <= Long.MAX_VALUE ushr 8); v=(v shl 8) or (b[at+it].toLong() and 255) }
        return v
    }
    data class Box(val tag:String,val payload:Long,val end:Long)
    fun box(at:Long,limit:Long):Box? {
        if(limit-at<8) return null
        val b=bytes(at,8); val short=uint(b,0,4);val header=if(short==1L)16 else 8
        if(limit-at<header) return null
        val length=when(short){0L->limit-at;1L->uint(bytes(at+8,8),0,8);else->short}
        if(length<header || length>limit-at) return null
        return Box(b.copyOfRange(4,8).decodeToString(),at+header,at+length)
    }
    fun movie(start:Long,limit:Long):Long? {
        var at=start;var moov=false;var mdat=false;var n=0
        val tags=setOf("ftyp","moov","mdat","free","skip","wide","uuid","meta","moof","mfra","sidx","styp","pdin","emsg","prft")
        while(at<limit) {
            if(++n>4096)return null
            val b=box(at,limit) ?: return if(moov&&mdat)at else null
            if(b.tag !in tags)return if(moov&&mdat)at else null
            if(at==start && (b.tag!="ftyp" || b.end-b.payload<8))return null
            moov=moov||b.tag=="moov";mdat=mdat||b.tag=="mdat";at=b.end
        }
        return if(moov&&mdat)at else null
    }
    if(size<12)return null
    val head=bytes(0,12)
    if(head[0]==0xff.toByte() && head[1]==0xd8.toByte()) {
        var pos=2L;var buffer=byteArrayOf();var index=0
        fun byte():Int {
            require(pos<size)
            if(index==buffer.size){buffer=bytes(pos,minOf(65536L,size-pos).toInt());index=0}
            pos++;return buffer[index++].toInt() and 255
        }
        fun skip(n:Int){repeat(n){byte()}}
        var scan=false;var ended=false
        while(pos<size) {
            val first=byte()
            if(first!=255){require(scan);continue}
            var tag=byte();while(tag==255)tag=byte()
            if(scan && (tag==0 || tag in 0xd0..0xd7))continue
            if(tag==0xd9){ended=true;break}
            require(tag!=0 && tag!=0xd8)
            if(tag==1 || tag in 0xd0..0xd7)continue
            val length=(byte() shl 8) or byte();require(length>=2);skip(length-2)
            scan=tag==0xda
        }
        if(!ended)return null
        val imageEnd=pos
        // Ordinary layout is immediately after EOI; bounded padding search also accepts OEM gaps.
        var at=imageEnd;val searchEnd=minOf(size,imageEnd+32L*1024*1024);var candidates=0
        while(at+16<=searchEnd) {
            val data=bytes(at,minOf(65536L,searchEnd-at).toInt())
            for(i in 4 until data.size-3) {
                if(data[i]!=102.toByte()||data[i+1]!=116.toByte()||data[i+2]!=121.toByte()||data[i+3]!=112.toByte())continue
                if(++candidates>64)return null
                val start=at+i-4;val end=movie(start,size) ?: continue
                return MotionPhotoSplit(imageEnd,start,end-start,false)
            }
            at+=data.size-7
        }
        return null
    }
    val first=box(0,size) ?: return null
    if(first.tag!="ftyp" || first.end-first.payload<8)return null
    val brands=bytes(first.payload,minOf(first.end-first.payload,256).toInt()).decodeToString()
    if(listOf("heic","heix","hevc","hevx","mif1","msf1").none{brands.contains(it)})return null
    var at=first.end;var n=0
    while(at<size) {
        if(++n>4096)return null
        val b=box(at,size) ?: return null
        if(b.tag=="mpvd") {
            require(b.end==size)
            val end=movie(b.payload,b.end) ?: return null
            return MotionPhotoSplit(at,b.payload,end-b.payload,true)
        }
        at=b.end
    }
    return null
}
