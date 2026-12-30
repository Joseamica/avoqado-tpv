package com.jaac.avoqado_tpv.features.ordering.data.dto

import com.google.gson.annotations.SerializedName

/**
 * Customer Data Transfer Object
 *
 * Maps backend Customer model (from customer.tpv.service.ts) to Android DTO.
 *
 * Backend structure (CustomerSearchResult):
 * ```typescript
 * {
 *   id: string
 *   firstName: string | null
 *   lastName: string | null
 *   email: string | null
 *   phone: string | null
 *   loyaltyPoints: number
 *   totalVisits: number
 *   totalSpent: number
 *   customerGroup: {
 *     id: string
 *     name: string
 *     color: string | null
 *   } | null
 * }
 * ```
 *
 * @see avoqado-server/docs/clients&promotions/CUSTOMER_LOYALTY_PROMOTIONS_REFERENCE.md
 */
data class CustomerDto(
    @SerializedName("id")
    val id: String,

    @SerializedName("firstName")
    val firstName: String?,

    @SerializedName("lastName")
    val lastName: String?,

    @SerializedName("email")
    val email: String?,

    @SerializedName("phone")
    val phone: String?,

    @SerializedName("loyaltyPoints")
    val loyaltyPoints: Int,

    @SerializedName("totalVisits")
    val totalVisits: Int,

    @SerializedName("totalSpent")
    val totalSpent: Double,

    @SerializedName("customerGroup")
    val customerGroup: CustomerGroupDto?,

    /** El descuento asignado al cliente. Ausente (null) en servidores viejos y en clientes sin descuento. */
    @SerializedName("descuentoDelCliente")
    val descuentoDelCliente: DescuentoDelClienteDto? = null,

    /** hz:e255fb63:D1. Ausente = se ve todo, o un servidor anterior. */
    @SerializedName("contactoOculto")
    val contactoOculto: ContactoOcultoDto? = null,

    @SerializedName("nombreRepetido")
    val nombreRepetido: Boolean? = null
)

data class ContactoOcultoDto(
    @SerializedName("telefono") val telefono: Boolean?,
    @SerializedName("correo") val correo: Boolean?
)

/** `type` llega como "PERCENTAGE" o "FIXED_AMOUNT"; cualquier otro valor se ignora al pasarlo al dominio. */
data class DescuentoDelClienteDto(
    @SerializedName("discountId") val discountId: String,
    @SerializedName("name") val name: String,
    @SerializedName("type") val type: String,
    @SerializedName("value") val value: Double,
    @SerializedName("maxDiscountAmount") val maxDiscountAmount: Double?
)

/**
 * Customer Group DTO
 *
 * Represents customer segment (VIP, Employee, Regular, etc.)
 */
data class CustomerGroupDto(
    @SerializedName("id")
    val id: String,

    @SerializedName("name")
    val name: String,

    @SerializedName("color")
    val color: String?
)

/**
 * Quick Create Customer Request
 *
 * Minimal data for creating a customer during checkout.
 */
data class QuickCreateCustomerRequest(
    @SerializedName("firstName")
    val firstName: String?,

    @SerializedName("lastName")
    val lastName: String?,

    @SerializedName("phone")
    val phone: String?,

    @SerializedName("email")
    val email: String?
)

/**
 * Customer Search Response wrapper
 *
 * Backend returns: { message: string, data: Customer[], correlationId: string }
 */
data class CustomerSearchResponse(
    @SerializedName("message")
    val message: String?,

    @SerializedName("data")
    val data: List<CustomerDto>,

    @SerializedName("correlationId")
    val correlationId: String?
)

/**
 * Single Customer Response wrapper
 *
 * Backend returns: { message: string, data: Customer, correlationId: string }
 */
data class CustomerResponse(
    @SerializedName("message")
    val message: String?,

    @SerializedName("data")
    val data: CustomerDto,

    @SerializedName("correlationId")
    val correlationId: String?
)

// ============================================================================
// Order-Customer Relationship DTOs (Multi-Customer Support)
// ============================================================================

/**
 * Order-Customer DTO
 *
 * Represents the junction between an order and a customer (many-to-many).
 * Backend response from: GET/POST /orders/{orderId}/customers
 */
data class OrderCustomerDto(
    @SerializedName("id")
    val id: String,

    @SerializedName("orderId")
    val orderId: String,

    @SerializedName("customerId")
    val customerId: String,

    @SerializedName("customer")
    val customer: CustomerDto,

    @SerializedName("isPrimary")
    val isPrimary: Boolean,

    @SerializedName("addedAt")
    val addedAt: String  // ISO datetime string
)

/**
 * Add Customer to Order Request
 *
 * POST /tpv/venues/{venueId}/orders/{orderId}/customers
 */
data class AddCustomerToOrderRequest(
    @SerializedName("customerId")
    val customerId: String
)

/**
 * Create and Add Customer to Order Request
 *
 * POST /tpv/venues/{venueId}/orders/{orderId}/customers/create
 * At least one field (firstName, phone, or email) is required.
 */
data class CreateAndAddCustomerRequest(
    @SerializedName("firstName")
    val firstName: String? = null,

    @SerializedName("phone")
    val phone: String? = null,

    @SerializedName("email")
    val email: String? = null
)

/**
 * Order Customers Response wrapper
 *
 * Backend returns: { success: true, data: OrderCustomer[] }
 */
data class OrderCustomersResponse(
    @SerializedName("success")
    val success: Boolean,

    @SerializedName("data")
    val data: List<OrderCustomerDto>,

    @SerializedName("message")
    val message: String?
)

/**
 * hz:0e9fdf20:D1 · Un anticipo pagado en línea de una cita de hoy, sin usar. [amount] llega como TEXTO en pesos («300») y [startsAt] en
 * UTC. [guestName] es el nombre de la cita: con un teléfono compartido puede no ser el del cliente elegido. [paidWhenBooking] (hz:0e9fdf20:D4):
 * lo pagó al reservar, y entonces se llama «depósito»; un SERVIDOR anterior no lo manda y se queda en «anticipo».
 */
data class AnticipoSinUsarDto(
    @SerializedName("reservationId") val reservationId: String,
    @SerializedName("guestName") val guestName: String?,
    @SerializedName("startsAt") val startsAt: String,
    @SerializedName("serviceName") val serviceName: String?,
    @SerializedName("amount") val amount: String,
    @SerializedName("paidWhenBooking") val paidWhenBooking: Boolean = false
)

/**
 * hz:0e9fdf20:D1 · La cuenta de una cita de hoy que ya descuenta su anticipo. [remaining] es lo que falta por cobrar, como TEXTO en pesos:
 * «0» es que ya se cobró, aunque luego se haya reembolsado. [productIds] son los servicios de la cita. Con [isTableOrder], se cobra en Mesas y
 * no en «Cuentas por cobrar». [paidWhenBooking], como en [AnticipoSinUsarDto].
 */
data class CuentaDeCitaDto(
    @SerializedName("guestName") val guestName: String?,
    @SerializedName("startsAt") val startsAt: String,
    @SerializedName("orderNumber") val orderNumber: String?,
    @SerializedName("productIds") val productIds: List<String>?,
    @SerializedName("remaining") val remaining: String,
    @SerializedName("isTableOrder") val isTableOrder: Boolean? = null,
    @SerializedName("paidWhenBooking") val paidWhenBooking: Boolean = false
)

/** Una cita sale en una lista o en la otra, nunca en las dos. Un SERVIDOR anterior no manda [accounts]. */
data class AnticiposSinUsarResponse(
    @SerializedName("deposits") val deposits: List<AnticipoSinUsarDto>? = null,
    @SerializedName("accounts") val accounts: List<CuentaDeCitaDto>? = null
)
