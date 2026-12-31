-dontobfuscate

-keep class com.plza.recomp.NativeHost { *; }
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class com.plza.recomp.GameActivity {
    static byte[] askTextInput(byte[], byte[], byte[], byte[], int, int);
}
-keepclassmembers class * {
    void onRumble(int, float, float);
}
