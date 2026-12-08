package com.jarvis.assistant

import android.app.Application
import com.jarvis.assistant.brain.ConversationStore
import com.jarvis.assistant.data.JarvisDatabase

class JarvisApp : Application() {
    val database: JarvisDatabase by lazy { JarvisDatabase.getInstance(this) }

    override fun onCreate() {
        super.onCreate()
        ConversationStore.init(this)
    }
}
