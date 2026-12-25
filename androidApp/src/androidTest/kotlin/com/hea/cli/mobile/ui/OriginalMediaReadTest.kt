package com.hea.cli.mobile.ui
import android.content.ContentUris
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.common.scope.AccountScope
import com.hea.cli.common.scope.ServerIdentity
import com.hea.cli.fs.ContentRef
import com.hea.cli.mobile.storage.AndroidContentAccess
import com.hea.cli.mobile.storage.AndroidPlatformStorage
import com.hea.cli.protocol.common.Outcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.security.MessageDigest
/** Explicit simulator fixture only; no login, queue mutation or upload. */
@RunWith(AndroidJUnit4::class)
class OriginalMediaReadTest {
 @Test fun originalBytesRequireGrantAndMatchFixture() = runBlocking {
  val ins=InstrumentationRegistry.getInstrumentation();val args=InstrumentationRegistry.getArguments()
  val path=requireNotNull(args.getString("sourcePath"));val expected=requireNotNull(args.getString("sourceSha256"));val allowed=args.getString("expectAllowed")=="true"
  val context=ins.targetContext;val files=MediaStore.Files.getContentUri("external")
  val id=context.contentResolver.query(files,arrayOf("_id"),"_data=?",arrayOf(path),null)!!.use {assertTrue(it.moveToFirst());it.getLong(0)}
  val ref=ContentRef(ContentUris.withAppendedId(files,id).toString())
  val scope=AccountScope(ServerIdentity("r45-original-media"),"fixture")
  val locations=(AndroidPlatformStorage(context).locate(scope) as Outcome.Success).value
  val source=AndroidContentAccess(context,locations).source(ref)
  if(!allowed) {
   try {source.open(0);fail("must not return redacted original")}
   catch(expectedFailure:SecurityException) {assertEquals("original_media_permission_required",expectedFailure.message)}
  } else {
   val reader=source.open(0);val hash=MessageDigest.getInstance("SHA-256")
   try {while(true) {val bytes=reader.read(65536) ?: break;hash.update(bytes)}} finally {reader.close()}
   assertEquals(expected,hash.digest().joinToString(""){"%02x".format(it)})
  }
 }
}
