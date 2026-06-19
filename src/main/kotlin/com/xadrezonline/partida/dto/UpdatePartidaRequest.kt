package com.xadrezonline.partida.dto

import com.xadrezonline.partida.ModoTempo
import jakarta.validation.constraints.NotNull

data class UpdatePartidaRequest(
    @field:NotNull(message = "Modo de tempo é obrigatório")
    val modoTempo: ModoTempo
)
