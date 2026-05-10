package com.huji.couchmirage

import android.app.Application
import android.util.Log
import com.google.firebase.FirebaseApp
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class CouchMirageApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        // Initialize Firebase as early as possible so any subsequent component
        // (repositories, ViewModels, Hilt-injected services) sees a ready instance.
        // Without this, activities previously had to guard every call with a
        // late FirebaseApp.initializeApp in onCreate.
        try {
            FirebaseApp.initializeApp(this)
        } catch (e: Exception) {
            Log.e("CouchMirageApp", "Firebase initialization failed", e)
        }
    }
}
