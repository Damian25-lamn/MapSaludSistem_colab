package ec.edu.mapsalud.dto

import ec.edu.mapsalud.enum.CenterType

data class CentroMedicoDtoRemote(
    val id: String = "",
    val name: String = "",
    val address: String = "",
    val description: String = "",
    val type: String = CenterType.PUBLICO.name,
    val specialties: List<String> = emptyList(),
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val imageUrl: String = "",
    // Campos provenientes del modelo de simulación espacial (QGIS / GAMA)
    val nivelSaturacion: Double = 0.0,            // Ratio de saturación (ej. 0.12 = 12%, >1.0 = colapsado)
    val nivelSaturacionTexto: String = "baja",   // Nivel textual ("baja", "media", "alta")
    val tiempoEsperaSimuladoMin: Double = 0.0,   // Tiempo promedio de espera en minutos (espera_promedio)
    val capacidadTotal: Int = 0,                 // Capacidad total de atención
    val enAtencion: Int = 0,                     // Pacientes en atención simultánea
    val colaEspera: Int = 0,                     // Pacientes en cola
    val zonaSeguraCercana: String = "",          // Zona segura asignada (ej: "Parque El Heraldo (305 m)")
    val distZonaSeguraM: Double = 0.0            // Distancia a la zona segura en metros
)