package com.jarvis.assistant

import android.app.Application
import com.jarvis.assistant.data.JarvisDatabase

class JarvisApp : Application() {
    val database: JarvisDatabase by lazy { JarvisDatabase.getInstance(this) }
}
