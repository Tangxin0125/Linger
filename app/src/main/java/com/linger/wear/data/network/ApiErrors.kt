package com.linger.wear.data.network

import java.io.IOException

class ApiException(
    message: String,
    val authFailure: Boolean = false,
    cause: Throwable? = null,
    val serverMessage: String? = null,
    val httpStatus: Int? = null,
) : IOException(message, cause)

class OfflineException : IOException("Linger is offline")
