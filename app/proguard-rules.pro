# jaudiotagger memakai refleksi & kelas yang tidak ada di Android (javax.imageio, java.awt)
-keep class org.jaudiotagger.** { *; }
-dontwarn org.jaudiotagger.**
-dontwarn javax.imageio.**
-dontwarn java.awt.**
-dontwarn javax.swing.**
# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-keep,includedescriptorclasses class walktag.core.**$$serializer { *; }
-keepclassmembers class walktag.core.** { *** Companion; kotlinx.serialization.KSerializer serializer(...); }
