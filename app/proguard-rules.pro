# Called from native code by name.
-keep class org.torproject.arti.** { *; }
-keep class info.guardianproject.arti.** { *; }

# Paho finds its log and network classes by name.
-keep class org.eclipse.paho.client.mqttv3.logging.** { *; }
-keep class org.eclipse.paho.client.mqttv3.internal.*NetworkModuleFactory { *; }
-keepnames class org.eclipse.paho.client.mqttv3.spi.**
-keepclassmembers class org.eclipse.paho.client.mqttv3.internal.nls.** { *; }
-dontwarn org.eclipse.paho.client.mqttv3.internal.websocket.**

-dontwarn javax.naming.**

# Created by name. Room and WorkManager keep the classes themselves but not their constructors,
# and without those the release build crashes as soon as it starts.
-keep class * extends androidx.room.RoomDatabase { void <init>(); }
-keep class * extends androidx.work.InputMerger { void <init>(); }
