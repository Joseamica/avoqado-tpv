package com.jaac.avoqado_tpv.core.di

import com.jaac.avoqado_tpv.BuildConfig
import com.jaac.avoqado_tpv.core.data.network.ApiService
import com.jaac.avoqado_tpv.core.data.network.interceptors.AuthInterceptor
import com.jaac.avoqado_tpv.core.data.network.interceptors.InterceptorDeHoraDelAparato
import com.jaac.avoqado_tpv.core.data.network.interceptors.LoggingInterceptor
import com.jaac.avoqado_tpv.core.data.network.interceptors.PruebaDeOrigenInterceptor
import com.jaac.avoqado_tpv.core.data.network.interceptors.TenantInterceptor
import com.jaac.avoqado_tpv.core.data.network.interceptors.TokenAuthenticator
import com.jaac.avoqado_tpv.core.data.network.interceptors.VersionGateInterceptor
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.CertificatePinner
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

/**
 * Network Module
 *
 * Provides Retrofit, OkHttp, and ApiService instances
 * Configured with:
 * - Authentication interceptor (JWT token)
 * - Tenant interceptor (venueId header)
 * - Logging interceptor (DEBUG only)
 * - Certificate pinning (PRODUCTION ONLY)
 * - Connection timeout (30s)
 * - Read/Write timeout (30s)
 *
 * **Certificate Pinning:**
 * Protects against man-in-the-middle (MITM) attacks by validating server certificates.
 * Pins are only applied in RELEASE builds to avoid blocking development/staging servers.
 *
 * **How to Get Certificate Pins:**
 * 1. Run: `openssl s_client -connect api.avoqado.io:443 | openssl x509 -pubkey -noout | openssl pkey -pubin -outform der | openssl dgst -sha256 -binary | openssl enc -base64`
 * 2. Or use CertificatePinner logging in DEBUG: `.certificatePinner(CertificatePinner.Builder().build())`
 * 3. Connect to server → Check Logcat for "Certificate pinning failure!" → Copy SHA256 hash
 */
@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    /**
     * Base URL for API
     *
     * Uses PROD URL for production flavor, DEV URL for sandbox flavor.
     * This allows productionDebug to use the real API while sandboxDebug uses ngrok.
     */
    @Provides
    @Singleton
    fun provideBaseUrl(): String {
        return if (BuildConfig.BLUMON_ENV == "PROD") {
            BuildConfig.API_BASE_URL  // Production: api.avoqado.io
        } else {
            BuildConfig.API_BASE_URL_DEV  // Sandbox: ngrok dev server
        }
    }

    /**
     * Certificate Pinner for SSL pinning
     *
     * **DISABLED (2025-12-26):**
     * Certificate pinning is disabled for all builds. HTTPS provides sufficient
     * security for a POS app communicating with its own backend.
     *
     * **Why disabled:**
     * - Let's Encrypt certificates rotate every 90 days
     * - Requires app updates to maintain pins (operational burden)
     * - Risk of bricking deployed terminals if pins expire
     * - HTTPS already prevents MITM attacks for trusted CAs
     *
     * **If you need to re-enable pinning:**
     * 1. Get current pin: openssl s_client -connect api.avoqado.io:443 | openssl x509 -pubkey -noout | openssl pkey -pubin -outform der | openssl dgst -sha256 -binary | openssl enc -base64
     * 2. Add BOTH current AND backup pins (root CA)
     * 3. Set up monitoring for certificate expiration
     * 4. Have a process to update pins before expiration
     *
     * @return null (pinning disabled)
     */
    @Provides
    @Singleton
    fun provideCertificatePinner(): CertificatePinner? {
        // Certificate pinning disabled - HTTPS is sufficient for our use case
        // This prevents app failures when Render rotates certificates
        return null
    }

    /**
     * OkHttpClient with interceptors, authenticator, and timeouts
     *
     * **Interceptor vs Authenticator:**
     * - Interceptor: Runs BEFORE request (adds headers)
     * - Authenticator: Runs AFTER 401 response (refreshes token)
     *
     * **Lazy Injection:**
     * TokenAuthenticator uses Lazy<AuthRepository> to break dependency cycle.
     * This is safe because Authenticator is only called AFTER OkHttpClient is fully constructed.
     */
    @Provides
    @Singleton
    fun provideOkHttpClient(
        authInterceptor: AuthInterceptor,
        tenantInterceptor: TenantInterceptor,
        tokenAuthenticator: TokenAuthenticator,  // ✅ Handles 401 with token refresh
        versionGateInterceptor: VersionGateInterceptor,  // 🚨 Handles 426 Upgrade Required
        certificatePinner: CertificatePinner?,
        slowNetworkInterceptor: com.jaac.avoqado_tpv.core.data.network.interceptors.SlowNetworkInterceptor  // 🐢 DEBUG: Simulate slow network
    ): OkHttpClient {
        return OkHttpClient.Builder()
            // Interceptors (order matters!)
            .addInterceptor(slowNetworkInterceptor) // 🐢 DEBUG: Slow network simulation (first, before auth)
            .addInterceptor(authInterceptor)        // Add JWT token + version headers
            .addInterceptor(tenantInterceptor)      // Add venueId
            .addInterceptor(versionGateInterceptor) // 🚨 Handle 426 Upgrade Required
            .addInterceptor(PruebaDeOrigenInterceptor) // hz:5cb412ad:D1: sólo Avoqado rechaza un cobro guardado
            .addInterceptor(LoggingInterceptor.create())  // Log requests (DEBUG only)
            .addNetworkInterceptor(InterceptorDeHoraDelAparato()) // hz:nube0000:na45839e: de red, para que cada reenvío diga su hora

            // Authenticator (handles 401 responses with token refresh)
            .authenticator(tokenAuthenticator)       // ✅ Refresh token on 401

            // Per-request timeouts
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)

            // 🛡️ HTTP/2 keep-alive — kills stale connections after Doze/wake within 15s.
            // Without this, the OS or NAT can silently kill an idle TCP connection while OkHttp
            // keeps it in the pool. Next request reuses the zombie connection and hangs until
            // readTimeout (30s). This was the root cause of "Sin conexión al servidor",
            // "Verificando sesión...", "Procesando chip..." stalls reported at Doña Simona
            // and other PAX terminals after long idle periods. See OkHttp docs:
            // https://square.github.io/okhttp/3.x/okhttp/okhttp3/OkHttpClient.Builder.html#pingInterval-long-java.util.concurrent.TimeUnit-
            .pingInterval(15, TimeUnit.SECONDS)

            // 🛡️ Total call budget — even if connect/read/write each cap at 30s, callTimeout
            // bounds the entire call (DNS + TCP + TLS + headers + body + retry). This caps the
            // worst-case "loading state" duration at 25s instead of 30s+ on bad networks.
            .callTimeout(25, TimeUnit.SECONDS)

            // Retry on connection failure (helps when pingInterval evicts a dead conn mid-call)
            .retryOnConnectionFailure(true)

            // hz:d4e88578:D1: OkHttp deja 5 a la vez por servidor y la terminal habla con uno solo. La entrada con PIN pide cinco por aquí:
            // con ese tope, el latido, la renovación de la sesión y las ventas guardadas esperaban a que acabara. Con 10 conservan sus
            // cinco lugares de siempre.
            .dispatcher(okhttp3.Dispatcher().apply { maxRequestsPerHost = 10 })

            // Certificate pinning (PRODUCTION ONLY)
            .apply {
                certificatePinner?.let { pinner ->
                    certificatePinner(pinner)
                }
            }

            .build()
    }

    /**
     * Payment-specific OkHttpClient with shorter timeouts.
     *
     * This client is used ONLY for backend payment recording calls
     * (`recordFastPayment` / `recordOrderPayment`) so offline queue fallback
     * activates faster when backend is slow/unreachable.
     *
     * Important: This does NOT affect Blumon SDK networking.
     */
    @Provides
    @Singleton
    @PaymentClient
    fun providePaymentOkHttpClient(
        okHttpClient: OkHttpClient
    ): OkHttpClient {
        return okHttpClient.newBuilder()
            // hz:41d22374:D2 · Codex r15 #2 y r16 #1: su propia fila (OkHttp deja 5 a la vez por servidor en cada fila), como el
            // del arranque: registrar un cobro nunca espera detrás del latido, la sonda, el ticket del negocio u otra consulta.
            .dispatcher(okhttp3.Dispatcher())
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            // 🛡️ Total call budget for payment recording — fail-fast so offline queue activates
            // sooner if backend is unreachable. Inherits pingInterval(15s) from the parent client.
            .callTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    /** Las dos preguntas del logo de arranque, con tope corto y su propia fila (encargo 097e01; ver [ConsultasDelArranque]). */
    @Provides
    @Singleton
    @ArranqueClient
    fun provideArranqueOkHttpClient(okHttpClient: OkHttpClient): OkHttpClient = ConsultasDelArranque.cliente(okHttpClient)

    @Provides
    @Singleton
    fun provideApiDelArranque(
        @ArranqueClient okHttpClient: OkHttpClient,
        baseUrl: String
    ): com.jaac.avoqado_tpv.core.data.network.ApiDelArranque = Retrofit.Builder()
        .baseUrl(baseUrl)
        .client(okHttpClient)
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(com.jaac.avoqado_tpv.core.data.network.ApiDelArranque::class.java)

    /**
     * Retrofit instance with Gson converter
     */
    @Provides
    @Singleton
    fun provideRetrofit(
        okHttpClient: OkHttpClient,
        baseUrl: String
    ): Retrofit {
        return Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(okHttpClient)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
    }

    /**
     * Payment-specific Retrofit with shorter timeout client.
     */
    @Provides
    @Singleton
    @PaymentClient
    fun providePaymentRetrofit(
        @PaymentClient okHttpClient: OkHttpClient,
        baseUrl: String
    ): Retrofit {
        return Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(okHttpClient)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
    }

    /**
     * ApiService interface for making API calls
     */
    @Provides
    @Singleton
    fun provideVentaGuardadaApi(retrofit: Retrofit): com.jaac.avoqado_tpv.features.payment.data.api.VentaGuardadaApi =
        retrofit.create(com.jaac.avoqado_tpv.features.payment.data.api.VentaGuardadaApi::class.java)

    @Provides
    @Singleton
    fun providePermissionOverrideApi(retrofit: Retrofit): com.jaac.avoqado_tpv.features.permissions.data.override.PermissionOverrideApi =
        retrofit.create(com.jaac.avoqado_tpv.features.permissions.data.override.PermissionOverrideApi::class.java)

    @Provides
    @Singleton
    fun provideApiService(retrofit: Retrofit): ApiService {
        return retrofit.create(ApiService::class.java)
    }

    /** hz:41d22374:D2 · El ticket del negocio pedido en segundo plano, por su propio carril (ver [CarrilDeFondo]). */
    @Provides
    @Singleton
    @TicketDeFondo
    fun provideApiDeFondo(okHttpClient: OkHttpClient, baseUrl: String): ApiService = Retrofit.Builder()
        .baseUrl(baseUrl)
        .client(CarrilDeFondo.cliente(okHttpClient))
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(ApiService::class.java)

    /** D36: «atrás» antes de cobrar en «Cobrar» retira la venta que se creó al tocar «Cobrar» (`RetiroDeVentaSinCobro`). */
    @Provides
    @Singleton
    fun provideRetiroDeVentaApi(retrofit: Retrofit): com.jaac.avoqado_tpv.features.checkout.data.RetiroDeVentaApi =
        retrofit.create(com.jaac.avoqado_tpv.features.checkout.data.RetiroDeVentaApi::class.java)

    /**
     * TablesApiService — módulo Mesas (`features/tables/`, Plan C), SOLO `tpv/…`.
     *
     * Retrofit propio del módulo (Task 2), separado a propósito de [ApiService] —
     * `features/tables/` no importa de `features/ordering/`/`features/checkout/` (D-3
     * del plan), así que tampoco comparte su interfaz Retrofit aunque reutilice el
     * mismo [Retrofit]/[OkHttpClient] subyacente.
     */
    @Provides
    @Singleton
    fun provideTablesApiService(retrofit: Retrofit): com.jaac.avoqado_tpv.features.tables.data.api.TablesApiService {
        return retrofit.create(com.jaac.avoqado_tpv.features.tables.data.api.TablesApiService::class.java)
    }

    /** hz:f0b1dac7:D1: el cierre en $0.00 de Mesas, en vivo (ver KDoc de [com.jaac.avoqado_tpv.features.tables.data.api.CierreEnCeroApi]). */
    @Provides
    @Singleton
    fun provideCierreEnCeroApi(retrofit: Retrofit): com.jaac.avoqado_tpv.features.tables.data.api.CierreEnCeroApi =
        retrofit.create(com.jaac.avoqado_tpv.features.tables.data.api.CierreEnCeroApi::class.java)

    /** Tienda híbrida: «Pedidos por pagar» (`features/onlineorders/`), SOLO `tpv/…`. */
    @Provides
    @Singleton
    fun provideOnlineOrdersApiService(retrofit: Retrofit): com.jaac.avoqado_tpv.features.onlineorders.data.OnlineOrdersApiService =
        retrofit.create(com.jaac.avoqado_tpv.features.onlineorders.data.OnlineOrdersApiService::class.java)

    /**
     * La calificación ya pagado: por su propia fila y con tope corto. Es pública, así que no renueva la sesión; y si falla no pasa nada, por
     * eso no espera ni le quita lugar a un cobro.
     */
    @Provides
    @Singleton
    fun provideCalificacionApi(okHttpClient: OkHttpClient, baseUrl: String): com.jaac.avoqado_tpv.features.calificacion.CalificacionApi = Retrofit.Builder()
        .baseUrl(baseUrl)
        .client(CarrilDeFondo.cliente(okHttpClient).newBuilder().callTimeout(8, TimeUnit.SECONDS).authenticator(okhttp3.Authenticator.NONE).build())
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(com.jaac.avoqado_tpv.features.calificacion.CalificacionApi::class.java)

    /** Las checadas por subir (`ColaDeChecadas`): su propio carril, y un rechazo nunca intenta renovar la sesión de quien esté adentro. */
    @Provides
    @Singleton
    fun provideChecadorApi(okHttpClient: OkHttpClient, baseUrl: String): com.jaac.avoqado_tpv.features.timeclock.data.remote.ChecadorApi = Retrofit.Builder()
        .baseUrl(baseUrl)
        .client(CarrilDeFondo.cliente(okHttpClient).newBuilder().authenticator(okhttp3.Authenticator.NONE).build())
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(com.jaac.avoqado_tpv.features.timeclock.data.remote.ChecadorApi::class.java)

    /** hz:0e9fdf20:D11: «Cuentas por cobrar» (`features/cuentas/`). */
    @Provides
    @Singleton
    fun provideCuentasPorCobrarApi(retrofit: Retrofit): com.jaac.avoqado_tpv.features.cuentas.data.CuentasPorCobrarApi =
        retrofit.create(com.jaac.avoqado_tpv.features.cuentas.data.CuentasPorCobrarApi::class.java)

    /**
     * Tienda híbrida, parte 2: las CONSULTAS de saldo y de la llave de un cobro (`GiftCardsTpvApi`) van por el Retrofit de siempre, que
     * reintenta en una conexión nueva si la del pool estaba muerta (full-testing H1: «Sin conexión» falso tras unos minutos sin uso).
     */
    @Provides
    @Singleton
    fun provideGiftCardsTpvApi(retrofit: Retrofit): com.jaac.avoqado_tpv.features.giftcards.data.GiftCardsTpvApi =
        retrofit.create(com.jaac.avoqado_tpv.features.giftcards.data.GiftCardsTpvApi::class.java)

    /**
     * Codex r1 #1, r4 y r5: OkHttp no reenvía SOLO el cobro con saldo (una copia que nadie conoce): sin `retryOnConnectionFailure`, sin seguir
     * redirecciones (307/308 repiten el cuerpo) y sin el reintento de un 503 con `Retry-After: 0` (se le quita esa cabecera antes de que la
     * vea el reintento de OkHttp). Los reenvíos los decide el repositorio, con la misma llave. Lo que queda: el `TokenAuthenticator` repite
     * tras un 401, que sale antes de tocar el dinero, y un 421 de HTTP/2 (no lo produce esta ruta).
     *
     * Full-testing H1: sin reintento, una conexión que el SERVIDOR cerró por estar dormida («unexpected end of stream») no tendría salida.
     * Por eso este cliente no guarda conexiones ociosas (pool propio con 0): cada cobro sale por una conexión nueva. Un cobro es raro; el
     * apretón de manos de más no se nota.
     */
    fun clienteDeCobroConSaldo(base: OkHttpClient): OkHttpClient = base.newBuilder()
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .addNetworkInterceptor { chain ->
            val respuesta = chain.proceed(chain.request())
            if (respuesta.code == 503 && respuesta.header("Retry-After") != null) {
                respuesta.newBuilder().removeHeader("Retry-After").build()
            } else {
                respuesta
            }
        }
        .build()

    /**
     * El COBRO con saldo (`CobroConSaldoApi`), con [clienteDeCobroConSaldo]. Retrofit de 25 s: el cobro puede esperar en el SERVIDOR hasta
     * ~15 s el candado de su llave, más de lo que aguanta el cliente de pagos.
     */
    @Provides
    @Singleton
    fun provideCobroConSaldoApi(okHttpClient: OkHttpClient, baseUrl: String): com.jaac.avoqado_tpv.features.giftcards.data.CobroConSaldoApi =
        Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(clienteDeCobroConSaldo(okHttpClient))
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(com.jaac.avoqado_tpv.features.giftcards.data.CobroConSaldoApi::class.java)
}
