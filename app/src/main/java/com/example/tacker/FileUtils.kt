package com.example.tacker

import android.content.Context
import java.io.File
import java.io.InputStream

/** Copy any InputStream to a File. */
fun copyStreamToFile(input: InputStream, outputFile: File) {
    input.use { inputStream ->
        outputFile.outputStream().use { outputStream ->
            inputStream.copyTo(outputStream)
        }
    }
}

/**
 * Copy a file from assets to internal storage (if not already copied)
 * and return a File pointing to it.
 */
fun getFileFromAssets(context: Context, fileName: String): File {
    val outFile = File(context.cacheDir, fileName)
    if (!outFile.exists()) {
        context.assets.open(fileName).use { input ->
            copyStreamToFile(input, outFile)
        }
    }
    return outFile
}

/** Small helper to read an InputStream into a String. */
fun InputStream.readToString(): String =
    this.bufferedReader().use { it.readText() }
