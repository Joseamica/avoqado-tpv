package com.jaac.avoqado_tpv.features.payment.data.dto

import com.google.gson.annotations.SerializedName
import com.jaac.avoqado_tpv.features.ordering.data.dto.CustomerDto

data class ClienteDelCobroResponse(@SerializedName("customer") val customer: CustomerDto? = null)
