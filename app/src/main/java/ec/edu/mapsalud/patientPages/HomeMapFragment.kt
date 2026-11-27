package ec.edu.mapsalud.patientPages

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ArrayAdapter
import android.widget.ListPopupWindow
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.OnMapReadyCallback
import com.google.android.gms.maps.SupportMapFragment
import com.google.android.gms.maps.model.BitmapDescriptor
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.Marker
import com.google.android.gms.maps.model.MarkerOptions
import com.google.maps.android.data.geojson.GeoJsonLayer
import com.google.maps.android.data.geojson.GeoJsonPolygonStyle
import ec.edu.mapsalud.R
import ec.edu.mapsalud.databinding.FragmentHomeMapBinding
import ec.edu.mapsalud.dto.CentroMedicoDtoRemote
import ec.edu.mapsalud.remote.impl.CentroMedicoRepositoryImpl
import ec.edu.mapsalud.usercases.centrosUC.GetAllCentersUC
import ec.edu.mapsalud.utils.ThemeUtils
import ec.edu.mapsalud.viewmodel.CentroMedicoViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import kotlin.getValue

class HomeMapFragment : Fragment(R.layout.fragment_home_map), OnMapReadyCallback {

    private var _binding: FragmentHomeMapBinding? = null
    private val binding get() = _binding!!
    private lateinit var mMap: GoogleMap
    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private val centroMedicoRepository = CentroMedicoRepositoryImpl()
    private val centroMedicoVM by viewModels<CentroMedicoViewModel>()

    private var centroSeleccionado: CentroMedicoDtoRemote? = null
    private var listaCompletaCentros = emptyList<CentroMedicoDtoRemote>()

    private lateinit var popupWindow: ListPopupWindow
    private var sugerenciasActuales = emptyList<CentroMedicoDtoRemote>()

    private var geoJsonIsocronasLayer: GeoJsonLayer? = null
    private var geoJsonZonasSegurasLayer: GeoJsonLayer? = null
    private var isocronasVisibles = false
    private var zonasSegurasVisibles = false

    // Control del simulador visual de flujo de personas/pacientes
    private var simulacionJob: Job? = null
    private var simulandoFlujo = false
    private val agentesActivos = mutableListOf<AgenteSimulacion>()
    private var nodosViasCache = emptyList<LatLng>()

    private data class AgenteSimulacion(
        val id: Int,
        var posOrigen: LatLng,
        var posDestino: LatLng,
        var centroDestino: CentroMedicoDtoRemote,
        val marker: Marker,
        var pasoActual: Int = 0,
        var totalPasos: Int = 30
    )

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        _binding = FragmentHomeMapBinding.bind(view)

        fusedLocationClient = LocationServices.getFusedLocationProviderClient(requireActivity())

        val mapFragment = childFragmentManager.findFragmentById(R.id.mapContainerFull) as? SupportMapFragment
        mapFragment?.getMapAsync(this)

        configurarBuscadorDesplegable()
        initListeners()
        initObservers()
    }

    private fun updateMapStyle(googleMap: GoogleMap) {
        try {
            if (ThemeUtils.isDark(requireContext())) {
                googleMap.setMapStyle(
                    com.google.android.gms.maps.model.MapStyleOptions.loadRawResourceStyle(
                        requireContext(), R.raw.map_style_dark
                    )
                )
            } else {
                googleMap.setMapStyle(null)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun configurarBuscadorDesplegable() {
        popupWindow = ListPopupWindow(requireContext()).apply {
            anchorView = binding.editBuscarCentro
            isModal = false
        }

        popupWindow.setOnItemClickListener { _, _, position, _ ->
            val centro = sugerenciasActuales[position]
            binding.editBuscarCentro.setText(centro.name)

            popupWindow.dismiss()
            ocultarTeclado()

            seleccionarCentroEnMapa(centro)
        }
    }

    private fun seleccionarCentroEnMapa(centro: CentroMedicoDtoRemote) {
        centroSeleccionado = centro
        binding.cardInfoHospitalMap.visibility = View.VISIBLE
        binding.txtNombreHospitalMap.text = centro.name
        binding.txtDireccionHospitalMap.text = centro.address

        val percentSat = (centro.nivelSaturacion * 100).toInt()
        val esperaMin = centro.tiempoEsperaSimuladoMin.toInt()

        val estadoTexto = when {
            centro.nivelSaturacion > 0.7 -> "🚨 Saturación Alta: ${percentSat}% | Espera: ~${esperaMin} min"
            centro.nivelSaturacion > 0.3 -> "⚠️ Saturación Media: ${percentSat}% | Espera: ~${esperaMin} min"
            else -> "🟢 Saturación Baja: ${percentSat}% | Espera: ~${esperaMin} min"
        }

        val colorTexto = when {
            centro.nivelSaturacion > 0.7 -> Color.parseColor("#D32F2F")
            centro.nivelSaturacion > 0.3 -> Color.parseColor("#F57C00")
            else -> Color.parseColor("#388E3C")
        }

        binding.txtSaturacionHospitalMap.text = estadoTexto
        binding.txtSaturacionHospitalMap.setTextColor(colorTexto)

        if (centro.zonaSeguraCercana.isNotBlank()) {
            binding.txtZonaSeguraHospitalMap.visibility = View.VISIBLE
            binding.txtZonaSeguraHospitalMap.text = "🛡️ Zona Segura: ${centro.zonaSeguraCercana}"
        } else {
            binding.txtZonaSeguraHospitalMap.visibility = View.GONE
        }

        mMap.animateCamera(
            CameraUpdateFactory.newLatLngZoom(
                LatLng(centro.latitude, centro.longitude),
                16f
            )
        )
    }

    private fun ocultarTeclado() {
        val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(binding.editBuscarCentro.windowToken, 0)
        binding.editBuscarCentro.clearFocus()
    }

    private fun initListeners() {
        binding.cardInfoHospitalMap.setOnClickListener {
            centroSeleccionado?.let { centro ->
                val intent = Intent(requireContext(), DatosHospital::class.java)
                intent.putExtra("ID_CENTRO", centro.id)
                intent.putExtra("NOMBRE_HOSPITAL", centro.name)
                startActivity(intent)
            }
        }

        binding.fabToggleIsochrones.setOnClickListener {
            toggleCapaIsocronas()
        }

        binding.fabToggleZonasSeguras.setOnClickListener {
            toggleCapaZonasSeguras()
        }

        binding.fabSimularFlujo.setOnClickListener {
            toggleSimulacionFlujo()
        }

        binding.editBuscarCentro.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val texto = s.toString().trim().quitarTildes()

                if (texto.isBlank()) {
                    sugerenciasActuales = emptyList()
                    popupWindow.dismiss()
                    mostrarCentros(listaCompletaCentros)
                } else {
                    sugerenciasActuales = listaCompletaCentros.filter {
                        it.name.quitarTildes().contains(texto, true) ||
                                it.address.quitarTildes().contains(texto, true)
                    }

                    if (sugerenciasActuales.isNotEmpty() && binding.editBuscarCentro.hasFocus()) {
                        val nombres = sugerenciasActuales.map { it.name }
                        val adapterSuggestions = ArrayAdapter(
                            requireContext(),
                            android.R.layout.simple_list_item_1,
                            nombres
                        )
                        popupWindow.setAdapter(adapterSuggestions)
                        popupWindow.show()
                    } else {
                        popupWindow.dismiss()
                    }
                }
            }

            override fun afterTextChanged(s: Editable?) {}
        })

        binding.editBuscarCentro.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                if (sugerenciasActuales.isNotEmpty()) {
                    val primerMatch = sugerenciasActuales.first()
                    binding.editBuscarCentro.setText(primerMatch.name)
                    seleccionarCentroEnMapa(primerMatch)
                } else {
                    Toast.makeText(requireContext(), "No se encontraron centros", Toast.LENGTH_SHORT).show()
                }
                popupWindow.dismiss()
                ocultarTeclado()
                true
            } else {
                false
            }
        }
    }

    private fun toggleCapaIsocronas() {
        try {
            if (geoJsonIsocronasLayer == null) {
                geoJsonIsocronasLayer = GeoJsonLayer(mMap, R.raw.isocronas_map_salud, requireContext())
                aplicarEstilosIsocronas(geoJsonIsocronasLayer!!)
            }

            if (isocronasVisibles) {
                geoJsonIsocronasLayer?.removeLayerFromMap()
                isocronasVisibles = false
                Toast.makeText(requireContext(), "Isócronas de accesibilidad ocultas", Toast.LENGTH_SHORT).show()
            } else {
                geoJsonIsocronasLayer?.addLayerToMap()
                isocronasVisibles = true
                Toast.makeText(requireContext(), "Capa Isócronas activada (5, 10 y 15 min)", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            e.printStackTrace()
            Toast.makeText(requireContext(), "No se pudo renderizar la capa de Isócronas", Toast.LENGTH_SHORT).show()
        }
    }

    private fun aplicarEstilosIsocronas(layer: GeoJsonLayer) {
        for (feature in layer.features) {
            val minutosStr = feature.getProperty("minutos")
                ?: feature.getProperty("tiempo")
                ?: feature.getProperty("time")
                ?: "15"
            val minutos = minutosStr.toIntOrNull() ?: 15

            val style = GeoJsonPolygonStyle()
            when {
                minutos <= 5 -> {
                    style.fillColor = Color.argb(90, 76, 175, 80) // Verde
                    style.strokeColor = Color.rgb(46, 125, 50)
                    style.strokeWidth = 3f
                }
                minutos <= 10 -> {
                    style.fillColor = Color.argb(90, 255, 235, 59) // Amarillo
                    style.strokeColor = Color.rgb(251, 192, 45)
                    style.strokeWidth = 3f
                }
                else -> {
                    style.fillColor = Color.argb(90, 244, 67, 54) // Rojo
                    style.strokeColor = Color.rgb(198, 40, 40)
                    style.strokeWidth = 3f
                }
            }
            feature.polygonStyle = style
        }
    }

    private fun toggleCapaZonasSeguras() {
        try {
            if (geoJsonZonasSegurasLayer == null) {
                geoJsonZonasSegurasLayer = GeoJsonLayer(mMap, R.raw.zonas_seguras, requireContext())
                aplicarEstilosZonasSeguras(geoJsonZonasSegurasLayer!!)
            }

            if (zonasSegurasVisibles) {
                geoJsonZonasSegurasLayer?.removeLayerFromMap()
                zonasSegurasVisibles = false
                Toast.makeText(requireContext(), "Zonas Seguras ocultas", Toast.LENGTH_SHORT).show()
            } else {
                geoJsonZonasSegurasLayer?.addLayerToMap()
                zonasSegurasVisibles = true
                Toast.makeText(requireContext(), "Capa de Zonas Seguras de Evacuación activada", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            e.printStackTrace()
            Toast.makeText(requireContext(), "No se pudo renderizar la capa de Zonas Seguras", Toast.LENGTH_SHORT).show()
        }
    }

    private fun aplicarEstilosZonasSeguras(layer: GeoJsonLayer) {
        for (feature in layer.features) {
            val style = GeoJsonPolygonStyle()
            style.fillColor = Color.argb(80, 3, 169, 244)  // Azul claro transparente
            style.strokeColor = Color.rgb(2, 119, 189)      // Azul oscuro
            style.strokeWidth = 2.5f
            feature.polygonStyle = style
        }
    }

    // Lógica del simulador visual de flujo de personas
    private fun obtenerNodosVias(): List<LatLng> {
        if (nodosViasCache.isNotEmpty()) return nodosViasCache
        val lista = mutableListOf<LatLng>()
        try {
            val inputStream = requireContext().resources.openRawResource(R.raw.vias_inaquito)
            val jsonString = inputStream.bufferedReader().use { it.readText() }
            val geoJson = JSONObject(jsonString)
            val features = geoJson.optJSONArray("features") ?: JSONArray()

            for (i in 0 until features.length()) {
                val feature = features.optJSONObject(i) ?: continue
                val geometry = feature.optJSONObject("geometry") ?: continue
                val coordinates = geometry.optJSONArray("coordinates") ?: continue

                for (j in 0 until coordinates.length()) {
                    val coord = coordinates.optJSONArray(j) ?: continue
                    if (coord.length() >= 2) {
                        val lon = coord.getDouble(0)
                        val lat = coord.getDouble(1)
                        lista.add(LatLng(lat, lon))
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        if (lista.isEmpty()) {
            lista.add(LatLng(-0.1746, -78.4804))
            lista.add(LatLng(-0.1655, -78.4757))
            lista.add(LatLng(-0.1739, -78.4871))
        }
        nodosViasCache = lista
        return lista
    }

    private fun crearIconoPersona(): BitmapDescriptor {
        val bitmap = Bitmap.createBitmap(28, 28, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paintCircle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FF6D00")
            style = Paint.Style.FILL
        }
        val paintStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        canvas.drawCircle(14f, 14f, 10f, paintCircle)
        canvas.drawCircle(14f, 14f, 10f, paintStroke)
        return BitmapDescriptorFactory.fromBitmap(bitmap)
    }

    private fun toggleSimulacionFlujo() {
        if (simulandoFlujo) {
            detenerSimulacionFlujo()
            Toast.makeText(requireContext(), "Simulación de flujo pausada", Toast.LENGTH_SHORT).show()
        } else {
            if (listaCompletaCentros.isEmpty()) {
                Toast.makeText(requireContext(), "No hay centros médicos cargados para la simulación", Toast.LENGTH_SHORT).show()
                return
            }
            iniciarSimulacionFlujo()
            Toast.makeText(requireContext(), "Simulación de flujo activa (agentes desplazándose en Iñaquito)", Toast.LENGTH_SHORT).show()
        }
    }

    private fun detenerSimulacionFlujo() {
        simulandoFlujo = false
        simulacionJob?.cancel()
        simulacionJob = null
        agentesActivos.forEach { it.marker.remove() }
        agentesActivos.clear()
    }

    private fun iniciarSimulacionFlujo() {
        detenerSimulacionFlujo()
        simulandoFlujo = true

        val nodos = obtenerNodosVias()
        val iconoPersona = crearIconoPersona()

        val numAgentes = (35..50).random()
        for (i in 0 until numAgentes) {
            val nodoOrigen = nodos.random()
            val centroDestino = listaCompletaCentros.random()
            val posDestino = LatLng(centroDestino.latitude, centroDestino.longitude)

            val marker = mMap.addMarker(
                MarkerOptions()
                    .position(nodoOrigen)
                    .icon(iconoPersona)
                    .anchor(0.5f, 0.5f)
                    .title("Paciente en desplazamiento #$i")
            ) ?: continue

            agentesActivos.add(
                AgenteSimulacion(
                    id = i,
                    posOrigen = nodoOrigen,
                    posDestino = posDestino,
                    centroDestino = centroDestino,
                    marker = marker,
                    pasoActual = 0,
                    totalPasos = (25..45).random()
                )
            )
        }

        simulacionJob = viewLifecycleOwner.lifecycleScope.launch(Dispatchers.Main) {
            while (simulandoFlujo && isActive) {
                delay(220L)

                for (idx in agentesActivos.indices) {
                    val agente = agentesActivos[idx]
                    agente.pasoActual++

                    val frac = agente.pasoActual.toFloat() / agente.totalPasos.toFloat()
                    if (frac >= 1.0f) {
                        val centro = agente.centroDestino
                        val centroActualizado = centro.copy(
                            enAtencion = centro.enAtencion + 1,
                            colaEspera = if (centro.enAtencion >= centro.capacidadTotal) centro.colaEspera + 1 else centro.colaEspera,
                            nivelSaturacion = (centro.enAtencion + 1).toDouble() / centro.capacidadTotal.coerceAtLeast(1),
                            tiempoEsperaSimuladoMin = centro.tiempoEsperaSimuladoMin + 1.2
                        )

                        val indexCentro = listaCompletaCentros.indexOfFirst { it.id == centro.id }
                        if (indexCentro != -1) {
                            val mutableList = listaCompletaCentros.toMutableList()
                            mutableList[indexCentro] = centroActualizado
                            listaCompletaCentros = mutableList
                        }

                        if (centroSeleccionado?.id == centroActualizado.id) {
                            seleccionarCentroEnMapa(centroActualizado)
                        }

                        val nuevoOrigen = nodos.random()
                        val nuevoCentro = listaCompletaCentros.random()
                        agente.marker.position = nuevoOrigen

                        agentesActivos[idx] = agente.copy(
                            posOrigen = nuevoOrigen,
                            posDestino = LatLng(nuevoCentro.latitude, nuevoCentro.longitude),
                            centroDestino = nuevoCentro,
                            pasoActual = 0,
                            totalPasos = (25..45).random()
                        )
                    } else {
                        val latInterp = agente.posOrigen.latitude + (agente.posDestino.latitude - agente.posOrigen.latitude) * frac
                        val lonInterp = agente.posOrigen.longitude + (agente.posDestino.longitude - agente.posOrigen.longitude) * frac
                        agente.marker.position = LatLng(latInterp, lonInterp)
                    }
                }
            }
        }
    }

    private fun initObservers() {
        centroMedicoVM.centersList.observe(viewLifecycleOwner) { listaCentros ->
            if (!::mMap.isInitialized) return@observe
            mMap.clear()

            if (listaCentros.isEmpty()) {
                Toast.makeText(requireContext(), "No se encontraron centros médicos disponibles", Toast.LENGTH_LONG).show()
                return@observe
            }

            listaCompletaCentros = listaCentros
            mostrarCentros(listaCentros)
        }
    }

    private fun mostrarCentros(lista: List<CentroMedicoDtoRemote>) {
        mMap.clear()

        if (isocronasVisibles && geoJsonIsocronasLayer != null) {
            geoJsonIsocronasLayer?.addLayerToMap()
        }
        if (zonasSegurasVisibles && geoJsonZonasSegurasLayer != null) {
            geoJsonZonasSegurasLayer?.addLayerToMap()
        }

        if (lista.isEmpty()) {
            Toast.makeText(requireContext(), "No se encontraron centros médicos", Toast.LENGTH_SHORT).show()
            return
        }

        lista.forEach { centro ->
            val percentSat = (centro.nivelSaturacion * 100).toInt()
            val snippetText = "Saturación: ${percentSat}% | Espera: ${centro.tiempoEsperaSimuladoMin.toInt()} min"

            val marker = mMap.addMarker(
                MarkerOptions()
                    .position(LatLng(centro.latitude, centro.longitude))
                    .title(centro.name)
                    .snippet(snippetText)
            )
            marker?.tag = centro
        }
    }

    override fun onMapReady(googleMap: GoogleMap) {
        mMap = googleMap
        updateMapStyle(googleMap)
        centroMedicoVM.cargarTodosLosCentros(GetAllCentersUC(centroMedicoRepository))
        configurarUbicacionEnTiempoReal()

        mMap.setOnMarkerClickListener { marker ->
            val centro = marker.tag as? CentroMedicoDtoRemote
            if (centro != null) {
                seleccionarCentroEnMapa(centro)
            }
            true
        }

        mMap.setOnMapClickListener {
            binding.cardInfoHospitalMap.visibility = View.GONE
            centroSeleccionado = null
            binding.editBuscarCentro.setText("")
            popupWindow.dismiss()
            ocultarTeclado()
        }
    }

    private fun configurarUbicacionEnTiempoReal() {
        if (ActivityCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            ActivityCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            return
        }

        mMap.isMyLocationEnabled = true
        fusedLocationClient.lastLocation.addOnSuccessListener { location ->
            if (location != null) {
                val userLocation = LatLng(location.latitude, location.longitude)
                mMap.animateCamera(CameraUpdateFactory.newLatLngZoom(userLocation, 15f))
            }
        }
    }

    override fun onDestroyView() {
        detenerSimulacionFlujo()
        super.onDestroyView()
        _binding = null
    }

    fun String.quitarTildes(): String {
        val textoNormalizado = Normalizer.normalize(this, Normalizer.Form.NFD)
        return textoNormalizado.replace(Regex("[\\p{InCombiningDiacriticalMarks}]"), "")
    }
}
