# Keep Room / Kotlin / Compose consumer rules working cleanly under R8.
-dontwarn java.lang.invoke.StringConcatFactory
# Optional JPEG2000 decoder referenced by PdfBox-Android's JPXFilter (not used for text tables).
-dontwarn com.gemalto.jp2.JP2Decoder
