package ec.edu.mapsalud.remote.impl

import android.location.Location
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import ec.edu.mapsalud.MapSaludApp
import ec.edu.mapsalud.R
import ec.edu.mapsalud.dto.CentroMedicoDtoRemote
import ec.edu.mapsalud.remote.inter.CentroMedicoRepository
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader

class CentroMedicoRepositoryImpl : CentroMedicoRepository {

    private val db = FirebaseFirestore.getInstance()

    override suspend fun getAllCenters(): Result<List<CentroMedicoDtoRemote>> {
        return runCatching {
            var centros = emptyList<CentroMedicoDtoRemote>()
            try {
                val snapshot = db.collection("centros_medicos").get().await()
                if (!snapshot.isEmpty) {
                    centros = snapshot.documents.mapNotNull { doc ->
                        doc.toObject(CentroMedicoDtoRemote::class.java)?.copy(id = doc.id)
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }

            if (centros.isEmpty()) {
                centros = cargarCentrosDesdeRaw()
            }
            centros
        }
    }

    override suspend fun getCenterById(id: String): Result<CentroMedicoDtoRemote?> {
        return runCatching {
            var centro: CentroMedicoDtoRemote? = null
            try {
                val snapshot = db.collection("centros_medicos").document(id).get().await()
                if (snapshot.exists()) {
                    centro = snapshot.toObject(CentroMedicoDtoRemote::class.java)?.copy(id = snapshot.id)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }

            if (centro == null) {
                centro = cargarCentrosDesdeRaw().find { it.id == id }
            }
            centro
        }
    }

    override suspend fun getCentersFiltered(
        userLat: Double,
        userLon: Double,
        type: String?,
        specialty: String?,
        radiusInMeters: Double
    ): Result<List<Pair<CentroMedicoDtoRemote, Float>>> = runCatching {

        var centros = emptyList<CentroMedicoDtoRemote>()
        try {
            val snapshot = db.collection("centros_medicos").get().await()
            if (!snapshot.isEmpty) {
                centros = snapshot.documents.mapNotNull { doc ->
                    doc.toObject(CentroMedicoDtoRemote::class.java)?.copy(id = doc.id)
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        if (centros.isEmpty()) {
            centros = cargarCentrosDesdeRaw()
        }

        val results = mutableListOf<Pair<CentroMedicoDtoRemote, Float>>()

        centros.forEach { centro ->
            val matchesType = type == null || type == "Todos" || centro.type.equals(type, ignoreCase = true)
            val matchesSpecialty = specialty == null || specialty == "Todas" || centro.specialties.contains(specialty)

            if (matchesType && matchesSpecialty) {
                val distanceResults = FloatArray(1)
                Location.distanceBetween(
                    userLat, userLon,
                    centro.latitude, centro.longitude,
                    distanceResults
                )

                val distance = distanceResults[0]

                if (distance <= radiusInMeters) {
                    results.add(centro to distance)
                }
            }
        }
        results.sortBy { it.second }
        results
    }

    override suspend fun addSpecialtyToCenter(idCenter: String, specialty: String): Result<Unit> = runCatching {
        try {
            db.collection("centros_medicos").document(idCenter)
                .update("specialties", FieldValue.arrayUnion(specialty))
                .await()
        } catch (e: Exception) {
            e.printStackTrace()
        }
        Unit
    }

    private fun cargarCentrosDesdeRaw(): List<CentroMedicoDtoRemote> {
        try {
            val context = MapSaludApp.instance

            // 1. Leer saturacion_centros.csv
            val saturacionMap = mutableMapOf<String, Map<String, String>>()
            try {
                val csvInputStream = context.resources.openRawResource(R.raw.saturacion_centros)
                val reader = BufferedReader(InputStreamReader(csvInputStream, Charsets.UTF_8))
                reader.readLine() // Header
                var line: String? = reader.readLine()
                while (line != null) {
                    val parts = line.split(",")
                    if (parts.size >= 14) {
                        val idCtr = parts.getOrNull(2)?.trim() ?: ""
                        if (idCtr.isNotEmpty()) {
                            val data = mutableMapOf<String, String>()
                            data["saturacion"] = parts.getOrNull(8)?.trim() ?: "0.0"
                            data["nivel"] = parts.getOrNull(9)?.trim() ?: "baja"
                            data["espera_promedio"] = parts.getOrNull(13)?.trim() ?: "0.0"
                            data["en_atencion"] = parts.getOrNull(6)?.trim() ?: "0"
                            data["cola"] = parts.getOrNull(7)?.trim() ?: "0"
                            data["zona_segura"] = if (parts.size > 17) parts[17].trim() else ""
                            data["dist_zona_segura_m"] = if (parts.size > 18) parts[18].trim() else "0.0"
                            saturacionMap[idCtr] = data
                        }
                    }
                    line = reader.readLine()
                }
                reader.close()
            } catch (e: Exception) {
                e.printStackTrace()
            }

            // 2. Leer centros_medicos.geojson
            val geoJsonInputStream = context.resources.openRawResource(R.raw.centros_medicos)
            val jsonString = geoJsonInputStream.bufferedReader().use { it.readText() }
            val geoJson = JSONObject(jsonString)
            val features = geoJson.getJSONArray("features")

            val listaCentros = mutableListOf<CentroMedicoDtoRemote>()

            for (i in 0 until features.length()) {
                val feature = features.getJSONObject(i)
                val properties = feature.optJSONObject("properties") ?: JSONObject()
                val geometry = feature.optJSONObject("geometry") ?: JSONObject()
                val coordinates = geometry.optJSONArray("coordinates") ?: JSONArray()

                val idCtr = properties.optString("id_ctr", "CS_$i")
                val nombre = properties.optString("nombre", "Centro Médico Iñaquito")
                val tipoStr = properties.optString("tipo", "clinic")
                val capacidad = properties.optInt("capacidad", 12)
                val especialidadesStr = properties.optString("especialidades", "medicina_general")

                val lon = if (coordinates.length() >= 2) coordinates.getDouble(0) else -78.48
                val lat = if (coordinates.length() >= 2) coordinates.getDouble(1) else -0.17

                val satData = saturacionMap[idCtr]
                val nivelSat = satData?.get("saturacion")?.toDoubleOrNull()
                    ?: properties.optDouble("saturacion", 0.1)
                val nivelTexto = satData?.get("nivel")
                    ?: properties.optString("nivel", "baja")
                val esperaProm = satData?.get("espera_promedio")?.toDoubleOrNull()
                    ?: properties.optDouble("espera_promedio", 0.0)
                val enAtenc = satData?.get("en_atencion")?.toIntOrNull()
                    ?: properties.optInt("en_atencion", 1)
                val cola = satData?.get("cola")?.toIntOrNull()
                    ?: properties.optInt("cola", 0)
                val zonaSeg = satData?.get("zona_segura")
                    ?: properties.optString("zona_segura", "Parque Iñaquito")
                val distZonaSeg = satData?.get("dist_zona_segura_m")?.toDoubleOrNull()
                    ?: properties.optDouble("dist_zona_segura_m", 150.0)

                val tipoEnum = when (tipoStr.lowercase()) {
                    "hospital", "msp", "iess", "publico" -> "PUBLICO"
                    else -> "PRIVADO"
                }

                val listaEspecialidades = especialidadesStr.split(",")
                    .map { it.trim().uppercase() }
                    .filter { it.isNotBlank() }

                val centro = CentroMedicoDtoRemote(
                    id = idCtr,
                    name = nombre,
                    address = "Iñaquito, Quito",
                    description = "Centro Georreferenciado en Iñaquito",
                    type = tipoEnum,
                    specialties = if (listaEspecialidades.isNotEmpty()) listaEspecialidades else listOf("MEDICINA_GENERAL"),
                    latitude = lat,
                    longitude = lon,
                    imageUrl = "",
                    nivelSaturacion = nivelSat,
                    nivelSaturacionTexto = nivelTexto,
                    tiempoEsperaSimuladoMin = esperaProm,
                    capacidadTotal = capacidad,
                    enAtencion = enAtenc,
                    colaEspera = cola,
                    zonaSeguraCercana = zonaSeg,
                    distZonaSeguraM = distZonaSeg
                )
                listaCentros.add(centro)
            }
            return listaCentros
        } catch (e: Exception) {
            e.printStackTrace()
            return emptyList()
        }
    }
}
