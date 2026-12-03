package com.example.autoclicker

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var btnToggle: Button
    private lateinit var tvStatus: TextView
    private lateinit var tvSelectedApps: TextView
    private var currentSelectedPackages = mutableListOf<String>()

    private val requestNotificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    // Memilih gambar dari galeri
    private val pickTemplate = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        uri ?: return@registerForActivityResult
        try {
            contentResolver.openInputStream(uri)?.use { input ->
                val f = File(filesDir, "my_template.png")
                f.outputStream().use { input.copyTo(it) }
                Toast.makeText(this, "Gambar centang berhasil disimpan!", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Gagal simpan gambar", Toast.LENGTH_SHORT).show()
        }
    }

    private val requestProjection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            ScreenCaptureService.start(this, result.resultCode, result.data!!)
            prefs.edit().putBoolean("service_enabled", true).apply()
            updateUI()
        } else {
            prefs.edit().putBoolean("service_enabled", false).apply()
            updateUI()
            Toast.makeText(this, "Izin capture ditolak", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        prefs = getSharedPreferences("auto_prefs", MODE_PRIVATE)
        btnToggle = findViewById(R.id.btnToggle)
        tvStatus = findViewById(R.id.tvStatus)
        tvSelectedApps = findViewById(R.id.tvSelectedApps)

        val savedPkgs = prefs.getString("target_packages", "").orEmpty()
        if (savedPkgs.isNotEmpty()) {
            currentSelectedPackages = savedPkgs.split(",").toMutableList()
        }

        findViewById<Button>(R.id.btnSelectApps).text = "Pilih APK Target (Rotasi)"
        findViewById<Button>(R.id.btnAccessibility).text = "1. Buka Pengaturan Accessibility"
        findViewById<Button>(R.id.btnOverlay).text = "2. Izin Display Over Other Apps"

        findViewById<Button>(R.id.btnSelectApps).setOnClickListener { showAppSelectionDialog() }
        
        findViewById<Button>(R.id.btnAccessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        
        findViewById<Button>(R.id.btnOverlay).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } else {
                Toast.makeText(this, "Izin overlay sudah aktif", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnSave).text = "3. PILIH GAMBAR CENTANG DARI GALERI"
        findViewById<Button>(R.id.btnSave).setOnClickListener {
            pickTemplate.launch("image/*")
        }

        btnToggle.setOnClickListener {
            val wantOn = !prefs.getBoolean("service_enabled", false)
            if (wantOn) {
                if (!File(filesDir, "my_template.png").exists()) {
                    Toast.makeText(this, "Pilih gambar centang dari galeri dulu!", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                if (currentSelectedPackages.isEmpty()) {
                    Toast.makeText(this, "Pilih minimal 1 APK target!", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                requestProjection.launch(mgr.createScreenCaptureIntent())
            } else {
                prefs.edit().putBoolean("service_enabled", false).apply()
                ScreenCaptureService.stop(this)
                updateUI()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updateUI()
    }

    private fun updateUI() {
        val enabled = prefs.getBoolean("service_enabled", false)
        btnToggle.text = if (enabled) "STOP" else "START"
        
        tvSelectedApps.text = if (currentSelectedPackages.isEmpty()) {
            "APK Terpilih: Belum ada."
        } else {
            "APK Terpilih (${currentSelectedPackages.size}):\n" + currentSelectedPackages.joinToString("\n") { "• ${getAppName(it)}" }
        }

        val isAccessEnabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty().contains(packageName)
        tvStatus.text = "Status Otomasi: ${if (enabled) "AKTIF" else "MATI"}\n" +
                        "Accessibility Service: ${if (isAccessEnabled) "AKTIF" else "MATI"}"
    }

    private fun getAppName(packageName: String): String {
        return try {
            val appInfo = packageManager.getApplicationInfo(packageName, 0)
            packageManager.getApplicationLabel(appInfo).toString()
        } catch (e: PackageManager.NameNotFoundException) {
            packageName
        }
    }

    private fun showAppSelectionDialog() {
        val pm = packageManager
        val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
            .filter { pm.getLaunchIntentForPackage(it.packageName) != null && it.packageName != packageName }
            .sortedBy { pm.getApplicationLabel(it).toString() }

        val appNames = apps.map { pm.getApplicationLabel(it).toString() }.toTypedArray()
        val appPackages = apps.map { it.packageName }.toTypedArray()
        val checkedItems = BooleanArray(apps.size) { currentSelectedPackages.contains(appPackages[it]) }

        AlertDialog.Builder(this)
            .setTitle("Pilih APK Target (Rotasi)")
            .setMultiChoiceItems(appNames, checkedItems) { _, which, isChecked ->
                val pkg = appPackages[which]
                if (isChecked && !currentSelectedPackages.contains(pkg)) currentSelectedPackages.add(pkg)
                else if (!isChecked) currentSelectedPackages.remove(pkg)
            }
            .setPositiveButton("OK") { _, _ -> 
                prefs.edit().putString("target_packages", currentSelectedPackages.joinToString(",")).putInt("current_apk_index", 0).apply()
                updateUI() 
            }
            .setNegativeButton("Batal", null)
            .show()
    }
}
