package com.nethesab.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

private const val ADMIN_PIN = "2020"

class MainActivity : ComponentActivity() {

    private var hasUsagePermission by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hasUsagePermission = UsageTracker.hasUsagePermission(this)

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFFF59E0B),
                    background = Color(0xFF0F1117),
                    surface = Color(0xFF181B23),
                    onPrimary = Color(0xFF111111),
                    onBackground = Color(0xFFE5E7EB),
                    onSurface = Color(0xFFE5E7EB)
                )
            ) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    NetHesaBScreen(hasPermission = hasUsagePermission)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        hasUsagePermission = UsageTracker.hasUsagePermission(this)
    }
}

@SuppressLint("HardwareIds")
@Composable
fun NetHesaBScreen(hasPermission: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("NetHesaBPrefs", Context.MODE_PRIVATE) }
    val db = remember { DatabaseHelper(context.applicationContext) }

    var pin by remember { mutableStateOf("") }
    var isLoggedIn by remember { mutableStateOf(false) }
    var isAdminMode by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }
    var isServerOnline by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf("") }

    // اطلاعات کاربر معمولی
    var userName by remember { mutableStateOf("") }
    var usedMb by remember { mutableStateOf(0.0) }
    var limitMb by remember { mutableStateOf(0.0) }
    var isBlocked by remember { mutableStateOf(false) }
    var appsList by remember { mutableStateOf<List<AppUsageItem>>(emptyList()) }

    // اطلاعات پنل مدیریت
    var adminUsersList by remember { mutableStateOf<List<AdminUser>>(emptyList()) }
    var activeTab by remember { mutableStateOf(0) }

    // دیالوگ حجم اضافه
    var extraGbTarget by remember { mutableStateOf<AdminUser?>(null) }
    var extraGbInput by remember { mutableStateOf("") }

    // فرم افزودن کاربر
    var newUserName by remember { mutableStateOf("") }
    var newUserMac by remember { mutableStateOf("") }
    var newUserPin by remember { mutableStateOf("") }
    var newUserLimit by remember { mutableStateOf("") }
    var formStatusMsg by remember { mutableStateOf("") }

    val userStatusMsgs = remember { mutableStateMapOf<Int, String>() }

    fun toEnDigits(input: String): String {
        val persian = "۰۱۲۳۴۵۶۷۸۹"
        val arabic = "٠١٢٣٤٥٦٧٨٩"
        val sb = StringBuilder()
        for (ch in input) {
            val pIdx = persian.indexOf(ch)
            val aIdx = arabic.indexOf(ch)
            when {
                pIdx >= 0 -> sb.append(pIdx)
                aIdx >= 0 -> sb.append(aIdx)
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun startAppService(asAdminServer: Boolean) {
        prefs.edit().putBoolean("is_admin_server", asAdminServer).apply()
        if (!asAdminServer) {
            val syncWork = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                "NetHesaBAutoSync",
                ExistingPeriodicWorkPolicy.KEEP,
                syncWork
            )
        }
        val serviceIntent = Intent(context, NetHesaBService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(serviceIntent)
        } else {
            context.startService(serviceIntent)
        }
    }

    fun refreshLocalAdminData() {
        scope.launch {
            val users = withContext(Dispatchers.IO) { db.getAllAdminUsers() }
            adminUsersList = users
        }
    }

    LaunchedEffect(isLoggedIn, isAdminMode) {
        if (isLoggedIn && isAdminMode) {
            launch(Dispatchers.IO) {
                LocalServer.syncWithLaptopOnce(db)
                val users = db.getAllAdminUsers()
                withContext(Dispatchers.Main) { adminUsersList = users }
            }
            while (true) {
                refreshLocalAdminData()
                delay(5000)
            }
        }
    }

    fun performLogin(enteredPin: String) {
        val cleanPin = toEnDigits(enteredPin.trim())
        if (cleanPin.isEmpty()) {
            errorMsg = "رمز را وارد کنید."
            return
        }

        errorMsg = ""

        if (cleanPin == ADMIN_PIN) {
            isAdminMode = true
            isLoggedIn = true
            isServerOnline = true
            startAppService(asAdminServer = true)
            refreshLocalAdminData()
            return
        }

        if (!hasPermission) {
            errorMsg = "ابتدا دسترسی آمار مصرف را فعال کنید."
            return
        }

        isLoading = true
        val deviceId = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown"

        scope.launch {
            var activeIp = prefs.getString("server_ip", "") ?: ""
            var loginRes = if (activeIp.isNotEmpty()) {
                ApiClient.login(activeIp, deviceId, cleanPin)
            } else {
                ServerResponse(false, statusCode = 0)
            }

            if (!loginRes.success && loginRes.statusCode == 0) {
                val foundIp = ApiClient.discoverServerIp()
                if (foundIp != null) {
                    activeIp = foundIp
                    prefs.edit().putString("server_ip", foundIp).apply()
                    loginRes = ApiClient.login(foundIp, deviceId, cleanPin)
                }
            }

            isLoading = false

            if (loginRes.success) {
                isAdminMode = false
                prefs.edit()
                    .putBoolean("is_authenticated", true)
                    .putString("pin", cleanPin)
                    .putBoolean("remember", true)
                    .putString("user_name", loginRes.userName)
                    .putFloat("limit_mb", loginRes.limitMb.toFloat())
                    .putBoolean("is_blocked", loginRes.blocked)
                    .apply()

                startAppService(asAdminServer = false)

                userName = loginRes.userName
                usedMb = loginRes.usedMb
                limitMb = loginRes.limitMb
                isBlocked = loginRes.blocked
                isServerOnline = true
                isLoggedIn = true

                launch {
                    val apps = withContext(Dispatchers.IO) {
                        UsageTracker.getMonthlyWifiUsage(context)
                    }
                    appsList = apps
                    if (apps.isNotEmpty() && activeIp.isNotEmpty()) {
                        val reportRes = ApiClient.reportUsage(activeIp, deviceId, cleanPin, apps)
                        if (reportRes.success) {
                            usedMb = reportRes.usedMb
                            isBlocked = reportRes.blocked
                            prefs.edit().putBoolean("is_blocked", reportRes.blocked).apply()
                        }
                    }
                }
                return@launch
            }

            if (loginRes.statusCode == 401 || loginRes.statusCode == 403) {
                errorMsg = loginRes.message
                return@launch
            }

            val isAuth = prefs.getBoolean("is_authenticated", false)
            val savedPin = prefs.getString("pin", "") ?: ""
            val savedLimit = prefs.getFloat("limit_mb", 0f)

            if (isAuth && savedLimit > 0f && cleanPin == savedPin) {
                isAdminMode = false
                startAppService(asAdminServer = false)
                userName = prefs.getString("user_name", "کاربر") ?: "کاربر"
                limitMb = savedLimit.toDouble()
                isBlocked = prefs.getBoolean("is_blocked", false)
                isServerOnline = false
                isLoggedIn = true

                launch {
                    val localApps = withContext(Dispatchers.IO) {
                        UsageTracker.getMonthlyWifiUsage(context)
                    }
                    appsList = localApps
                    usedMb = localApps.sumOf { it.bytes } / (1024.0 * 1024.0)
                }
            } else if (!isAuth) {
                errorMsg = "سرور Net HesaB در شبکه پیدا نشد."
            } else {
                errorMsg = "رمز اشتباه است."
            }
        }
    }

    // دیالوگ ثبت حجم اضافه
    extraGbTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { extraGbTarget = null; extraGbInput = "" },
            containerColor = Color(0xFF181B23),
            title = { Text("حجم اضافه برای ${target.name}", color = Color(0xFFF59E0B), fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = extraGbInput,
                    onValueChange = { extraGbInput = it },
                    label = { Text("مقدار به گیگابایت (مثلاً 2)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val gb = toEnDigits(extraGbInput.trim()).toDoubleOrNull() ?: 0.0
                        if (gb > 0) {
                            scope.launch {
                                val (unblocked, mac) = withContext(Dispatchers.IO) {
                                    db.addExtraGb(target.id, gb)
                                }
                                if (unblocked && !mac.isNullOrEmpty()) {
                                    launch(Dispatchers.IO) { ModemController.allowMac(mac) }
                                }
                                userStatusMsgs[target.id] = if (unblocked) "+$gb GB اضافه شد و دسترسی باز شد" else "+$gb GB حجم اضافه ثبت شد"
                                launch(Dispatchers.IO) { LocalServer.syncWithLaptopOnce(db) }
                                refreshLocalAdminData()
                            }
                        }
                        extraGbTarget = null
                        extraGbInput = ""
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF59E0B))
                ) {
                    Text("ثبت", color = Color(0xFF111111), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { extraGbTarget = null; extraGbInput = "" }) {
                    Text("انصراف", color = Color(0xFF9CA3AF))
                }
            }
        )
    }

    if (isLoggedIn && isAdminMode) {
        Scaffold(
            containerColor = Color(0xFF0F1117),
            bottomBar = {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF181B23))
                        .navigationBarsPadding()
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = { activeTab = 0 },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (activeTab == 0) Color(0xFFF59E0B) else Color(0xFF232734)
                        ),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f).height(44.dp)
                    ) {
                        Text(
                            text = "لیست کاربران",
                            color = if (activeTab == 0) Color(0xFF111111) else Color(0xFFE5E7EB),
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                    }
                    Button(
                        onClick = { activeTab = 1 },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (activeTab == 1) Color(0xFFF59E0B) else Color(0xFF232734)
                        ),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f).height(44.dp)
                    ) {
                        Text(
                            text = "+ کاربر جدید",
                            color = if (activeTab == 1) Color(0xFF111111) else Color(0xFFE5E7EB),
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                    }
                }
            }
        ) { paddingValues ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF0F1117))
                    .statusBarsPadding()
                    .padding(paddingValues)
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Net HesaB", color = Color(0xFFF59E0B), fontSize = 24.sp, fontWeight = FontWeight.Bold)
                        Text("پنل مدیریت (همگام با لپ‌تاپ)", color = Color(0xFF10B981), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }

                    TextButton(
                        onClick = {
                            scope.launch(Dispatchers.IO) {
                                LocalServer.syncWithLaptopOnce(db)
                                val users = db.getAllAdminUsers()
                                withContext(Dispatchers.Main) { adminUsersList = users }
                            }
                        }
                    ) {
                        Text("سینک", color = Color(0xFF10B981), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }

                    TextButton(
                        onClick = {
                            pin = ""
                            isAdminMode = false
                            isLoggedIn = false
                        }
                    ) {
                        Text("قفل", color = Color(0xFFEF4444), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }

                if (activeTab == 0) {
                    if (adminUsersList.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("کاربری ثبت نشده است. «سینک» یا «+ کاربر جدید» را بزنید.", color = Color(0xFF9CA3AF), fontSize = 13.sp)
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(adminUsersList, key = { it.id }) { u ->
                                Card(
                                    shape = RoundedCornerShape(14.dp),
                                    colors = CardDefaults.cardColors(containerColor = Color(0xFF181B23)),
                                    border = BorderStroke(1.dp, Color(0xFF2A2F3D))
                                ) {
                                    Column(modifier = Modifier.padding(16.dp)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(u.name, color = Color(0xFFE5E7EB), fontSize = 16.sp, fontWeight = FontWeight.Bold)
                                                Text("MAC: ${u.mac.uppercase()} | PIN: ${u.pin}", color = Color(0xFF9CA3AF), fontSize = 11.sp)
                                            }
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(20.dp))
                                                    .background(if (u.blocked) Color(0x33EF4444) else Color(0x3310B981))
                                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                                            ) {
                                                Text(
                                                    text = if (u.blocked) "مسدود" else "فعال",
                                                    color = if (u.blocked) Color(0xFFEF4444) else Color(0xFF10B981),
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                        }

                                        Spacer(modifier = Modifier.height(10.dp))

                                        val pct = if (u.limitMb > 0) (u.usedMb / u.limitMb).toFloat().coerceIn(0f, 1f) else 0f
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text("مصرف: ${u.usedMb} MB", color = Color(0xFFF59E0B), fontSize = 13.sp)
                                            Text("سقف: ${u.limitMb} MB (${(pct * 100).toInt()}%)", color = Color(0xFF9CA3AF), fontSize = 13.sp)
                                        }

                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 6.dp)
                                                .height(8.dp)
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(Color(0xFF262A36))
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth(pct)
                                                    .fillMaxHeight()
                                                    .background(if (u.blocked) Color(0xFFEF4444) else Color(0xFFF59E0B))
                                            )
                                        }

                                        Text("آخرین سینک: ${u.lastSeen}", color = Color(0xFF9CA3AF), fontSize = 11.sp)

                                        if (u.apps.isNotEmpty()) {
                                            Spacer(modifier = Modifier.height(8.dp))
                                            AppTagsFlowRow(
                                                modifier = Modifier.fillMaxWidth(),
                                                mainAxisSpacing = 6.dp,
                                                crossAxisSpacing = 6.dp
                                            ) {
                                                u.apps.take(4).forEach { app ->
                                                    Box(
                                                        modifier = Modifier
                                                            .clip(RoundedCornerShape(6.dp))
                                                            .background(Color(0xFF232734))
                                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                                    ) {
                                                        Text("${app.name}: ${app.mb} MB", color = Color(0xFF9CA3AF), fontSize = 11.sp)
                                                    }
                                                }
                                            }
                                        }

                                        userStatusMsgs[u.id]?.let { msg ->
                                            Text(
                                                text = msg,
                                                color = if (msg.contains("پاسخی") || msg.contains("خطا")) Color(0xFFEF4444) else Color(0xFF10B981),
                                                fontSize = 12.sp,
                                                modifier = Modifier.padding(top = 8.dp),
                                                fontWeight = FontWeight.Bold
                                            )
                                        }

                                        Spacer(modifier = Modifier.height(12.dp))

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Button(
                                                onClick = { extraGbTarget = u },
                                                colors = ButtonDefaults.buttonColors(containerColor = Color(0x33F59E0B)),
                                                contentPadding = PaddingValues(horizontal = 6.dp),
                                                shape = RoundedCornerShape(8.dp),
                                                modifier = Modifier.weight(1.1f).height(36.dp)
                                            ) {
                                                Text("+ حجم اضافه", color = Color(0xFFF59E0B), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                            }

                                            Button(
                                                onClick = {
                                                    scope.launch {
                                                        userStatusMsgs[u.id] = "در حال ارسال درخواست..."
                                                        val oldUser = withContext(Dispatchers.IO) { db.getUserById(u.id) }
                                                        val oldSync = oldUser?.syncCount ?: 0
                                                        val oldBytes = oldUser?.usedBytes ?: 0L
                                                        LocalServer.sendPullSignal(oldUser?.lastIp)

                                                        var received = false
                                                        for (i in 0 until 12) {
                                                            delay(300)
                                                            val updated = withContext(Dispatchers.IO) { db.getUserById(u.id) }
                                                            if (updated != null && updated.syncCount > oldSync) {
                                                                val diffMb = Math.round(((updated.usedBytes - oldBytes) / (1024.0 * 1024.0)) * 100.0) / 100.0
                                                                userStatusMsgs[u.id] = if (diffMb > 0) "گزارش دریافت شد (+$diffMb MB)" else "گزارش دریافت شد (بدون تغییر)"
                                                                refreshLocalAdminData()
                                                                received = true
                                                                break
                                                            }
                                                        }
                                                        if (!received) userStatusMsgs[u.id] = "پاسخی از گوشی دریافت نشد"
                                                    }
                                                },
                                                colors = ButtonDefaults.buttonColors(containerColor = Color(0x3310B981)),
                                                contentPadding = PaddingValues(horizontal = 6.dp),
                                                shape = RoundedCornerShape(8.dp),
                                                modifier = Modifier.weight(1f).height(36.dp)
                                            ) {
                                                Text("گزارش زنده", color = Color(0xFF10B981), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                            }

                                            Button(
                                                onClick = {
                                                    scope.launch {
                                                        val res = withContext(Dispatchers.IO) { db.toggleUserBlock(u.id) }
                                                        if (res != null) {
                                                            val (nowBlocked, mac) = res
                                                            userStatusMsgs[u.id] = if (nowBlocked) "مسدود شد" else "رفع مسدودیت شد"
                                                            refreshLocalAdminData()
                                                            launch(Dispatchers.IO) {
                                                                if (nowBlocked) ModemController.blockMac(mac)
                                                                else ModemController.allowMac(mac)
                                                            }
                                                        }
                                                    }
                                                },
                                                colors = ButtonDefaults.buttonColors(
                                                    containerColor = if (u.blocked) Color(0x3310B981) else Color(0x33EF4444)
                                                ),
                                                contentPadding = PaddingValues(horizontal = 6.dp),
                                                shape = RoundedCornerShape(8.dp),
                                                modifier = Modifier.weight(0.9f).height(36.dp)
                                            ) {
                                                Text(
                                                    text = if (u.blocked) "آزاد کن" else "مسدود",
                                                    color = if (u.blocked) Color(0xFF10B981) else Color(0xFFEF4444),
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }

                                            Button(
                                                onClick = {
                                                    scope.launch {
                                                        withContext(Dispatchers.IO) { db.deleteUser(u.id) }
                                                        refreshLocalAdminData()
                                                    }
                                                },
                                                colors = ButtonDefaults.buttonColors(containerColor = Color(0x33EF4444)),
                                                contentPadding = PaddingValues(horizontal = 8.dp),
                                                shape = RoundedCornerShape(8.dp),
                                                modifier = Modifier.height(36.dp)
                                            ) {
                                                Text("حذف", color = Color(0xFFEF4444), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (activeTab == 1) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xFF181B23))
                            .verticalScroll(rememberScrollState())
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Text("ساخت اکانت کاربری جدید", color = Color(0xFFE5E7EB), fontSize = 18.sp, fontWeight = FontWeight.Bold)

                        OutlinedTextField(
                            value = newUserName,
                            onValueChange = { newUserName = it },
                            label = { Text("نام کاربر (مثلاً: علی)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = newUserMac,
                            onValueChange = { newUserMac = it },
                            label = { Text("MAC آدرس (مثلاً: 2a:0c:78:01:4b:92)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = newUserPin,
                            onValueChange = { newUserPin = it },
                            label = { Text("رمز شخصی - PIN (مثلاً: 1234)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = newUserLimit,
                            onValueChange = { newUserLimit = it },
                            label = { Text("سقف حجم مجاز (به گیگابایت)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.fillMaxWidth()
                        )

                        Button(
                            onClick = {
                                val name = newUserName.trim()
                                val mac = toEnDigits(newUserMac.trim())
                                val pinCode = toEnDigits(newUserPin.trim())
                                val limitGb = toEnDigits(newUserLimit.trim()).toDoubleOrNull() ?: 0.0

                                scope.launch {
                                    val (success, msg) = withContext(Dispatchers.IO) {
                                        db.addUser(name, mac, pinCode, limitGb)
                                    }
                                    formStatusMsg = msg
                                    if (success) {
                                        newUserName = ""; newUserMac = ""; newUserPin = ""; newUserLimit = ""
                                        launch(Dispatchers.IO) { LocalServer.syncWithLaptopOnce(db) }
                                        refreshLocalAdminData()
                                        delay(800)
                                        activeTab = 0
                                        formStatusMsg = ""
                                    }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF59E0B)),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth().height(50.dp)
                        ) {
                            Text("افزودن کاربر", color = Color(0xFF111111), fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        }

                        if (formStatusMsg.isNotEmpty()) {
                            Text(
                                text = formStatusMsg,
                                color = if (formStatusMsg.contains("موفقیت")) Color(0xFF10B981) else Color(0xFFEF4444),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.align(Alignment.CenterHorizontally)
                            )
                        }
                    }
                }
            }
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF0F1117))
                .statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Net HesaB", color = Color(0xFFF59E0B), fontSize = 26.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                val badgeText = when {
                    !isLoggedIn -> "قفل (نیاز به رمز)"
                    isBlocked -> "مسدود (اتمام حجم)"
                    isServerOnline -> "متصل و همگام"
                    else -> "حالت آفلاین"
                }
                val badgeColor = when {
                    !isLoggedIn -> Color(0xFF9CA3AF)
                    isBlocked -> Color(0xFFEF4444)
                    isServerOnline -> Color(0xFF10B981)
                    else -> Color(0xFFF59E0B)
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xFF181B23))
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(text = badgeText, color = badgeColor, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }

            if (!isLoggedIn) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xFF181B23))
                        .padding(20.dp)
                ) {
                    Text("ورود به Net HesaB", color = Color(0xFFE5E7EB), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text("رمز شخصی (یا رمز مدیریت) خود را وارد کنید.", color = Color(0xFF9CA3AF), fontSize = 13.sp)
                    Spacer(modifier = Modifier.height(16.dp))

                    OutlinedTextField(
                        value = pin,
                        onValueChange = { pin = it },
                        label = { Text("رمز عبور (PIN)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(14.dp))

                    if (!hasPermission) {
                        Button(
                            onClick = { context.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2A2F3D)),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth().height(48.dp)
                        ) {
                            Text("۱. فعال‌سازی مجوز آمار مصرف برنامه‌ها", color = Color(0xFFF59E0B), fontWeight = FontWeight.Bold)
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                    }

                    Button(
                        onClick = { performLogin(pin) },
                        enabled = !isLoading,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF59E0B)),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().height(50.dp)
                    ) {
                        Text(
                            text = if (isLoading) "در حال بررسی..." else "ورود",
                            color = Color(0xFF111111),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    if (errorMsg.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(text = errorMsg, color = Color(0xFFEF4444), fontSize = 13.sp)
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xFF181B23))
                        .padding(20.dp)
                ) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("سلام $userName", color = Color(0xFFE5E7EB), fontSize = 19.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        TextButton(onClick = { pin = ""; isLoggedIn = false }) {
                            Text("قفل برنامه", color = Color(0xFF9CA3AF), fontSize = 13.sp)
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Text(String.format("%.1f MB از %.0f MB مصرف شده", usedMb, limitMb), color = Color(0xFFF59E0B), fontSize = 15.sp, fontWeight = FontWeight.Bold)

                    val fraction = if (limitMb > 0) (usedMb / limitMb).toFloat().coerceIn(0f, 1f) else 0f
                    val barColor = if (isBlocked) Color(0xFFEF4444) else Color(0xFFF59E0B)

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp)
                            .height(12.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFF262A36))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(fraction)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(6.dp))
                                .background(barColor)
                        )
                    }

                    val rem = (limitMb - usedMb).coerceAtLeast(0.0)
                    Text(String.format("حجم باقیمانده: %.1f MB", rem), color = Color(0xFF9CA3AF), fontSize = 13.sp)
                }

                Spacer(modifier = Modifier.height(16.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xFF181B23))
                        .padding(20.dp)
                ) {
                    Text("پرمصرف‌ترین برنامه‌های شما (ماه جاری)", color = Color(0xFFE5E7EB), fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(12.dp))

                    if (appsList.isEmpty()) {
                        Text("در حال بارگذاری لیست مصرف...", color = Color(0xFF9CA3AF), fontSize = 13.sp)
                    } else {
                        appsList.take(8).forEach { app ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(app.name, color = Color(0xFFE5E7EB), fontSize = 14.sp, modifier = Modifier.weight(1f))
                                Text(String.format("%.1f MB", app.bytes / (1024.0 * 1024.0)), color = Color(0xFFF59E0B), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AppTagsFlowRow(
    modifier: Modifier = Modifier,
    mainAxisSpacing: Dp = 0.dp,
    crossAxisSpacing: Dp = 0.dp,
    content: @Composable () -> Unit
) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val mainSpacingPx = mainAxisSpacing.roundToPx()
        val crossSpacingPx = crossAxisSpacing.roundToPx()
        val placeables = measurables.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }

        val rows = mutableListOf<MutableList<Placeable>>()
        val rowWidths = mutableListOf<Int>()
        val rowHeights = mutableListOf<Int>()

        var currentRow = mutableListOf<Placeable>()
        var currentRowWidth = 0
        var currentRowHeight = 0
        val maxRowWidth = constraints.maxWidth

        for (placeable in placeables) {
            val neededWidth = if (currentRow.isEmpty()) placeable.width else placeable.width + mainSpacingPx
            if (currentRowWidth + neededWidth <= maxRowWidth || currentRow.isEmpty()) {
                currentRow.add(placeable)
                currentRowWidth += neededWidth
                currentRowHeight = maxOf(currentRowHeight, placeable.height)
            } else {
                rows.add(currentRow)
                rowWidths.add(currentRowWidth)
                rowHeights.add(currentRowHeight)

                currentRow = mutableListOf(placeable)
                currentRowWidth = placeable.width
                currentRowHeight = placeable.height
            }
        }
        if (currentRow.isNotEmpty()) {
            rows.add(currentRow)
            rowWidths.add(currentRowWidth)
            rowHeights.add(currentRowHeight)
        }

        val totalHeight = if (rows.isEmpty()) 0 else rowHeights.sum() + (rows.size - 1) * crossSpacingPx
        val width = maxOf(rowWidths.maxOrNull() ?: 0, constraints.minWidth)
        val height = maxOf(totalHeight, constraints.minHeight)

        layout(width, height) {
            var y = 0
            for (i in rows.indices) {
                var x = 0
                for (placeable in rows[i]) {
                    placeable.placeRelative(x, y)
                    x += placeable.width + mainSpacingPx
                }
                y += rowHeights[i] + crossSpacingPx
            }
        }
    }
}