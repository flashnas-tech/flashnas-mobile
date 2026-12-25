package com.hea.cli.mobile.ui

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hea.cli.mobile.app.AndroidClientApplication
import com.hea.cli.mobile.client.AndroidServerClient
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The actual gallery thumbnail loader must decode small originals, without preview fallback. */
@RunWith(AndroidJUnit4::class)
class SmallImageThumbnailIntegrationTest {
    @Test fun galleryLoaderDisplaysSmallImages(): Unit = runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val runtime=(context.applicationContext as AndroidClientApplication).client
        val result=JSONObject().put("passed",false);val samples=JSONArray()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var model: AppModel
                scenario.onActivity { model=ViewModelProvider(it)[AppModel::class.java] }
                withTimeout(60000) { while(model.state.value.account==null || model.state.value.busy) delay(100) }
                val server=AndroidServerClient(runtime)
                var page=1
                while(samples.length()<3) {
                    val batch=server.media(null,page++)
                    for(node in batch.items.filter { it.mimeType?.startsWith("image/")==true && (it.sizeBytes ?: Long.MAX_VALUE)<102400 }.take(3-samples.length())) {
                        val decoded=withContext(Dispatchers.Main) { model.thumbnail(node) }
                        assertTrue("Small image must load through gallery thumbnail path", decoded is ThumbnailResult.Ready)
                        val bitmap=(decoded as ThumbnailResult.Ready).bitmap
                        assertTrue(bitmap.width>0 && bitmap.height>0)
                        samples.put(JSONObject().put("itemId",node.id).put("bytes",node.sizeBytes).put("width",bitmap.width).put("height",bitmap.height))
                    }
                    if(!batch.hasMore) break
                }
                assertEquals(3,samples.length())
                result.put("passed",true)
            }
        } finally {
            result.put("samples",samples)
            File(context.getExternalFilesDir(null),"small-image-gallery.json").writeText(result.toString(2))
        }
    }
}
