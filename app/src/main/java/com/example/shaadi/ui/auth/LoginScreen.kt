package com.example.shaadi.ui.auth

import android.net.Uri
import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest
import coil.request.CachePolicy
import com.example.shaadi.BuildConfig
import com.example.shaadi.data.auth.AuthRepository
import com.example.shaadi.data.auth.CredentialStore
import com.example.shaadi.data.auth.LocalAuthRepository
import com.example.shaadi.data.auth.RemoteAuthRepository
import com.example.shaadi.data.auth.SupabaseAuthRepository
import com.example.shaadi.network.ProfilesService
import com.example.shaadi.network.SupabaseRestApiClient
import com.example.shaadi.util.JwtUtils
import kotlinx.coroutines.launch
import com.example.shaadi.ui.components.GradientButton

@Composable
fun LoginScreen(navController: NavController) {
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current

    val auth: AuthRepository = remember {
        when {
            BuildConfig.USE_SUPABASE_AUTH -> SupabaseAuthRepository.getInstance(context)
            BuildConfig.USE_REMOTE_AUTH -> RemoteAuthRepository.getInstance(context)
            else -> LocalAuthRepository.getInstance(context)
        }
    }
    val store = remember { CredentialStore(context.applicationContext) }
    val scope = rememberCoroutineScope()

    Column(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .weight(0.5f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            val request = ImageRequest.Builder(context)
                .data("file:///android_asset/Logo.png")
                .memoryCachePolicy(CachePolicy.DISABLED)
                .diskCachePolicy(CachePolicy.DISABLED)
                .build()
            val painter = rememberAsyncImagePainter(model = request)
            Image(
                painter = painter,
                contentDescription = "Logo",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        }

        val cfg = LocalConfiguration.current
        val horizPad = (cfg.screenWidthDp * 0.05f).dp
        Column(
            modifier = Modifier
                .weight(0.5f)
                .fillMaxWidth()
                .padding(start = horizPad, end = horizPad, top = 16.dp, bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(text = "Welcome Back", style = MaterialTheme.typography.headlineMedium)
            Spacer(modifier = Modifier.height(24.dp))

            OutlinedTextField(
                value = email,
                onValueChange = { email = it },
                label = { Text("Email") },
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(16.dp))

            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("Password") },
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(24.dp))

            if (error != null) {
                Text(text = error!!, color = MaterialTheme.colorScheme.error)
                Spacer(modifier = Modifier.height(12.dp))
            }

            GradientButton(
                text = "Login",
                onClick = {
                    error = null
                    scope.launch {
                        val result = auth.login(email.trim(), password)
                        if (result.isSuccess) {
                            if (BuildConfig.USE_SUPABASE_AUTH) {
                                val token = store.getToken()
                                if (token != null) {
                                    var userId = JwtUtils.getUserIdFromToken(token)
                                    if (userId == null) {
                                        val fetched = runCatching {
                                            val authRetrofit = com.example.shaadi.network.SupabaseApiClient.authedRetrofit(token)
                                            val authService = authRetrofit.create(com.example.shaadi.network.SupabaseAuthService::class.java)
                                            authService.getUser().id
                                        }
                                        if (fetched.isSuccess && !fetched.getOrNull().isNullOrBlank()) {
                                            userId = fetched.getOrNull()
                                        }
                                    }
                                    if (userId != null) {
                                        store.saveUserId(userId)
                                        val upsertResult = runCatching {
                                            val authRetrofit = com.example.shaadi.network.SupabaseApiClient.authedRetrofit(token)
                                            val authService = authRetrofit.create(com.example.shaadi.network.SupabaseAuthService::class.java)
                                            val me = authService.getUser()
                                            val meta = (me.userMetadata ?: me.rawUserMetaData) ?: emptyMap()
                                            fun str(key: String): String? = (meta[key] as? String)?.takeIf { it.isNotBlank() }
                                            fun intVal(key: String): Int? = when (val v = meta[key]) {
                                                is Number -> v.toInt()
                                                is String -> v.toIntOrNull()
                                                else -> null
                                            }

                                            val retrofit = SupabaseRestApiClient.authedRetrofit(token)
                                            val service = retrofit.create(ProfilesService::class.java)
                                            val body = listOf(
                                                ProfilesService.ProfileUpsertDto(
                                                    id = userId,
                                                    name = str("name") ?: email.substringBefore('@'),
                                                    age = intVal("age"),
                                                    height = str("height"),
                                                    religion = str("religion"),
                                                    caste = str("caste"),
                                                    profession = str("profession"),
                                                    location = str("location"),
                                                    imageUrl = str("image_url"),
                                                    about = str("about"),
                                                    gender = str("gender"),
                                                    annualIncome = str("annual_income"),
                                                    phoneNumber = str("phone_number")
                                                )
                                            )
                                            val resp = service.upsertProfiles(body)
                                            if (!resp.isSuccessful) {
                                                val err = try { resp.errorBody()?.string() } catch (_: Exception) { null }
                                                Log.w("LoginScreen", "Profile upsert not successful; http=${resp.code()} body=${err}")
                                            }
                                        }
                                        if (upsertResult.isFailure) {
                                            Log.e("LoginScreen", "Profile upsert failed", upsertResult.exceptionOrNull())
                                        }

                                        val pending = store.getPendingImageUri()
                                        if (pending != null) {
                                            val uploadResult = runCatching {
                                                val storageRetrofit = com.example.shaadi.network.SupabaseStorageApiClient.authedRetrofit(token)
                                                val storage = storageRetrofit.create(com.example.shaadi.network.SupabaseStorageService::class.java)
                                                val uri = Uri.parse(pending)
                                                val filename = "users_${userId}.jpg"
                                                val path = "users/$userId/$filename"
                                                val part = com.example.shaadi.network.SupabaseStorageService.buildFilePart(context, uri, filename = filename)
                                                val uploadResp = storage.upload(bucket = "profiles", path = path, file = part)
                                                if (!uploadResp.isSuccessful) {
                                                    val err = try { uploadResp.errorBody()?.string() } catch (_: Exception) { null }
                                                    Log.w("LoginScreen", "Image upload not successful; http=${uploadResp.code()} body=${err}")
                                                }
                                                val publicUrl = "${BuildConfig.SUPABASE_URL}/storage/v1/object/public/profiles/$path"
                                                val retrofit2 = SupabaseRestApiClient.authedRetrofit(token)
                                                val svc2 = retrofit2.create(ProfilesService::class.java)
                                                val update = listOf(
                                                    ProfilesService.ProfileUpsertDto(
                                                        id = userId,
                                                        name = null,
                                                        imageUrl = publicUrl
                                                    )
                                                )
                                                val updateResp = svc2.upsertProfiles(update)
                                                if (!updateResp.isSuccessful) {
                                                    val err = try { updateResp.errorBody()?.string() } catch (_: Exception) { null }
                                                    Log.w("LoginScreen", "Profile image_url update not successful; http=${updateResp.code()} body=${err}")
                                                }
                                                store.clearPendingImageUri()
                                            }
                                            if (uploadResult.isFailure) {
                                                Log.e("LoginScreen", "Image upload or profile image_url update failed", uploadResult.exceptionOrNull())
                                            }
                                        }
                                    } else {
                                        Log.w("LoginScreen", "Unable to parse userId from JWT; skipping upsert")
                                    }
                                } else {
                                    Log.w("LoginScreen", "No token after login; skipping upsert")
                                }
                            }
                            navController.navigate("home")
                        } else {
                            error = result.exceptionOrNull()?.message ?: "Login failed"
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(8.dp))
            GradientButton(
                text = "Login with Phone (OTP)",
                onClick = { navController.navigate("phone_login") },
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(16.dp))

            TextButton(onClick = { navController.navigate("signup") }) {
                Text("Don't have an account? Sign Up")
            }
        }
    }
}

 
