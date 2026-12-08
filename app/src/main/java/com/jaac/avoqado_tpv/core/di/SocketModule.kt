package com.jaac.avoqado_tpv.core.di

import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.realtime.SocketManager
import com.jaac.avoqado_tpv.core.session.SessionManager
import com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentCoordinator
import com.jaac.avoqado_tpv.core.remotepayment.RemotePaymentInbox
import com.jaac.avoqado_tpv.features.authentication.data.repository.AuthRepository
import dagger.Lazy
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * SocketModule - Hilt Dependency Injection module for Socket.IO
 *
 * Pattern: Singleton scope - one instance across entire app lifecycle
 *
 * Why Singleton?
 * - Socket connection should persist across screens
 * - Prevents multiple connections to same server
 * - Maintains connection state globally
 * - Events flow to all subscribers via SharedFlow
 *
 * Usage in ViewModel:
 * ```kotlin
 * @HiltViewModel
 * class PaymentViewModel @Inject constructor(
 *     private val socketManager: SocketManager
 * ) : ViewModel() {
 *     init {
 *         viewModelScope.launch {
 *             socketManager.events.collect { event ->
 *                 when (event) {
 *                     is SocketEvent.PaymentCompleted -> { ... }
 *                     else -> {}
 *                 }
 *             }
 *         }
 *     }
 * }
 * ```
 */
@Module
@InstallIn(SingletonComponent::class)
object SocketModule {

    /**
     * Provide SocketManager singleton
     *
     * Scope: Singleton (one instance for entire app)
     *
     * Why NOT provide IO.Socket directly?
     * - SocketManager encapsulates connection management
     * - Provides type-safe event parsing (JSON → SocketEvent)
     * - Handles reconnection logic
     * - Better testability (can mock SocketManager)
     */
    @Provides
    @Singleton
    fun provideSocketManager(
        secureStorage: SecureStorage,
        authRepositoryLazy: Lazy<AuthRepository>,
        sessionManager: SessionManager,
        remotePaymentInbox: RemotePaymentInbox,
        remotePaymentCoordinator: RemotePaymentCoordinator,
        paymentAttemptLedger: com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger,
        evidenciaEnElFolio: com.jaac.avoqado_tpv.features.cobropropio.EvidenciaEnElFolio,
    ): SocketManager {
        return SocketManager(
            secureStorage = secureStorage,
            authRepositoryLazy = authRepositoryLazy,
            sessionManager = sessionManager,
            remotePaymentInbox = remotePaymentInbox,
            remotePaymentCoordinator = remotePaymentCoordinator,
            paymentAttemptLedger = paymentAttemptLedger, // checkpoint 2 · N2: el aviso S5 se aplica durable en la libreta
            evidenciaEnElFolio = evidenciaEnElFolio, // Task 16: la evidencia de un folio del motor va a `intentos`
        )
    }
}
