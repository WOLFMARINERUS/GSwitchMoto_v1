package com.example.gswitchmoto

import android.app.Application
import org.conscrypt.Conscrypt
import java.security.Security

class GSwitchApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        if (Security.getProvider("Conscrypt") == null) {
            Security.insertProviderAt(Conscrypt.newProvider(), 1)
        }
    }
}
