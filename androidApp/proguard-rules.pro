# Keep source locations for private mapping.txt / Retrace diagnostics.
-keepattributes SourceFile,LineNumberTable,Signature,*Annotation*

# WorkManager stores these names in its database across application updates.
# Our WorkerFactory constructs them directly; members may still be optimized.
-keepnames class com.hea.cli.mobile.** extends androidx.work.ListenableWorker

# Room, kotlinx.serialization, AndroidX WebKit and JNI consumer rules come from
# their dependencies / proguard-android-optimize.txt. Do not keep all app code.
