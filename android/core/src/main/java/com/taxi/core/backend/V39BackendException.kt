package com.taxi.core.backend

class V39BackendException(
    message: String,
    val code: String
) : IllegalStateException(message)
