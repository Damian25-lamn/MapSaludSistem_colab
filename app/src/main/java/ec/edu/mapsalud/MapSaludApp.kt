package ec.edu.mapsalud

import android.app.Application
import ec.edu.mapsalud.config.CloudinaryConfig

class MapSaludApp : Application() {

    companion object {
        lateinit var instance: MapSaludApp
            private set
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        CloudinaryConfig.inicializar(this)
    }
}
