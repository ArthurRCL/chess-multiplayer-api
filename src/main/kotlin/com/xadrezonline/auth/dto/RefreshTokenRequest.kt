package com.xadrezonline.auth.dto

import jakarta.validation.constraints.NotBlank

data class RefreshTokenRequest(
    @field:NotBlank(message = "Refresh token é obrigatório")
    val refreshToken: String
)
