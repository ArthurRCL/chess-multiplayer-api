package com.xadrezonline.partida

import com.xadrezonline.partida.dto.MovimentoRequest
import com.xadrezonline.partida.dto.RematchRequest
import com.xadrezonline.partida.dto.UpdatePartidaRequest
import com.xadrezonline.usuario.UsuarioRepository
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.web.bind.annotation.*
import java.util.UUID

@RestController
@RequestMapping("/api/partidas")
@Tag(name = "Partidas", description = "Gerenciamento de partidas de xadrez")
@SecurityRequirement(name = "bearerAuth")
class PartidaController(
    private val partidaService: PartidaService,
    private val geminiService: GeminiService,
    private val usuarioRepository: UsuarioRepository,
    private val messagingTemplate: SimpMessagingTemplate
) {
    @PostMapping
    @Operation(summary = "Criar nova partida e obter link de convite")
    fun criarPartida(
        @AuthenticationPrincipal userDetails: UserDetails,
        @RequestParam(defaultValue = "SEM_LIMITE") modoTempo: ModoTempo
    ) = ResponseEntity.ok(
        partidaService.criarPartida(resolverUsuario(userDetails), modoTempo)
    )

    @GetMapping("/{id}")
    @Operation(summary = "Buscar informações de uma partida")
    fun buscarPartida(@PathVariable id: UUID) =
        ResponseEntity.ok(partidaService.buscarPartidaInfo(id))

    @PutMapping("/{id}")
    @Operation(summary = "Atualizar modo de tempo da partida (apenas criador, enquanto aguardando)")
    fun atualizarPartida(
        @PathVariable id: UUID,
        @Valid @RequestBody request: UpdatePartidaRequest,
        @AuthenticationPrincipal userDetails: UserDetails
    ) = ResponseEntity.ok(
        partidaService.atualizarPartida(id, resolverUsuario(userDetails), request)
    )

    @DeleteMapping("/{id}")
    @Operation(summary = "Deletar partida (apenas se aguardando, ou limpar histórico se finalizada)")
    fun deletarPartida(
        @PathVariable id: UUID,
        @AuthenticationPrincipal userDetails: UserDetails
    ): ResponseEntity<Void> {
        partidaService.deletarPartida(id, resolverUsuario(userDetails))
        return ResponseEntity.noContent().build()
    }

    @PostMapping("/{id}/entrar")
    @Operation(summary = "Ingressar em uma partida via link de convite")
    fun entrarNaPartida(
        @PathVariable id: UUID,
        @AuthenticationPrincipal userDetails: UserDetails
    ): ResponseEntity<com.xadrezonline.partida.dto.EstadoPartidaResponse> {
        val estado = partidaService.entrarNaPartida(id, resolverUsuario(userDetails))
        messagingTemplate.convertAndSend("/topic/partida/$id/estado", estado)
        return ResponseEntity.ok(estado)
    }

    @PostMapping("/{id}/solo")
    @Operation(summary = "Entrar na própria partida como os dois lados (modo solo/teste)")
    fun entrarModoSolo(
        @PathVariable id: UUID,
        @AuthenticationPrincipal userDetails: UserDetails
    ): ResponseEntity<com.xadrezonline.partida.dto.EstadoPartidaResponse> {
        val estado = partidaService.entrarModoSolo(id, resolverUsuario(userDetails))
        messagingTemplate.convertAndSend("/topic/partida/$id/estado", estado)
        return ResponseEntity.ok(estado)
    }

    @PostMapping("/{id}/desistir")
    @Operation(summary = "Desistir da partida atual")
    fun desistir(
        @PathVariable id: UUID,
        @AuthenticationPrincipal userDetails: UserDetails
    ) = ResponseEntity.ok(
        partidaService.desistir(id, resolverUsuario(userDetails))
    )

    @PostMapping("/{id}/revanche")
    @Operation(summary = "Solicitar revanche ao mesmo adversário com cores invertidas")
    fun solicitarRevanche(
        @PathVariable id: UUID,
        @AuthenticationPrincipal userDetails: UserDetails
    ): ResponseEntity<com.xadrezonline.partida.dto.EstadoPartidaResponse> {
        val (novaPartidaId, estado) = partidaService.solicitarRevanche(id, resolverUsuario(userDetails))

        // Broadcast na sala antiga para redirecionar os dois jogadores
        messagingTemplate.convertAndSend(
            "/topic/partida/$id/revanche",
            mapOf("novaPartidaId" to novaPartidaId)
        )
        return ResponseEntity.ok(estado)
    }

    @GetMapping("/historico")
    @Operation(summary = "Listar histórico de partidas do usuário autenticado")
    fun historico(@AuthenticationPrincipal userDetails: UserDetails) =
        ResponseEntity.ok(
            partidaService.historico(resolverUsuario(userDetails))
        )

    @GetMapping("/{id}/relatorio-ia")
    @Operation(summary = "Gerar relatório de desempenho estruturado via IA (Groq/LLaMA)")
    @Suppress("UNCHECKED_CAST")
    fun gerarRelatorioIA(@PathVariable id: UUID): ResponseEntity<Map<String, Any>> {
        return try {
            val relatorio = geminiService.gerarRelatorio(id)
            ResponseEntity.ok(relatorio)
        } catch (e: IllegalStateException) {
            val msg = e.message ?: "Erro ao gerar relatório"
            // Erros que vieram diretamente do Gemini contêm o body completo para diagnóstico
            if (msg.startsWith("GEMINI_HTTP_")) {
                val status = msg.substringAfter("GEMINI_HTTP_").substringBefore(":").toIntOrNull() ?: 502
                val body = msg.substringAfter(": ")

                val friendlyMsg = if (status == 429) {
                    // Extrai o retryDelay se disponível (ex: "retryDelay\":\"49s\"")
                    val retryMatch = Regex("\"retryDelay\"\\s*:\\s*\"(\\d+)s\"").find(body)
                    val retrySeconds = retryMatch?.groupValues?.get(1)

                    // Detecta se é quota zerada (limit: 0) ou rate limit temporário
                    val isQuotaZero = body.contains("\"limit\": 0") || body.contains("limit: 0")

                    when {
                        isQuotaZero ->
                            "⚠️ Quota free tier do Gemini esgotada ou zerada para este projeto.\n\n" +
                            "Verifique se sua API Key está associada ao projeto 'Generative Language Client' " +
                            "em aistudio.google.com/app/apikey (o projeto padrão do AI Studio com free tier ativo)."
                        retrySeconds != null ->
                            "⏱️ Limite por minuto atingido. Aguarde ${retrySeconds}s e tente novamente."
                        else ->
                            "Limite de requisições do Gemini atingido. Aguarde alguns segundos e tente novamente."
                    }
                } else if (status == 401 || status == 403) {
                    "Chave de API inválida ou sem permissão ($status). Verifique a GEMINI_API_KEY."
                } else {
                    "Erro $status do Gemini. Detalhe: ${body.take(200)}"
                }

                return ResponseEntity.status(502).body(mapOf("erro" to friendlyMsg))
            }
            ResponseEntity.status(400).body(mapOf("erro" to msg))
        } catch (e: NoSuchElementException) {
            ResponseEntity.status(404).body(mapOf("erro" to (e.message ?: "Partida não encontrada")))
        } catch (e: org.springframework.web.client.HttpClientErrorException) {
            val status = e.statusCode.value()
            val msg = when (status) {
                401, 403 -> "Chave de API inválida ou sem permissão. Verifique a GEMINI_API_KEY no servidor."
                429 -> "Limite de requisições atingido. Tente novamente em alguns segundos."
                else -> "Erro ${status} ao chamar a API de IA: ${e.message}"
            }
            ResponseEntity.status(502).body(mapOf("erro" to msg))
        } catch (e: Exception) {
            ResponseEntity.status(500).body(mapOf("erro" to "Erro interno ao gerar relatório: ${e.message}"))
        }
    }

    private fun resolverUsuario(userDetails: UserDetails) =
        usuarioRepository.findByEmail(userDetails.username)
            .orElseThrow { NoSuchElementException("Usuário não encontrado") }

    @ExceptionHandler(IllegalStateException::class)
    fun handleIllegalState(e: IllegalStateException): ResponseEntity<Map<String, String>> =
        ResponseEntity.badRequest().body(mapOf("erro" to (e.message ?: "Erro de estado")))

    @ExceptionHandler(NoSuchElementException::class)
    fun handleNotFound(e: NoSuchElementException): ResponseEntity<Map<String, String>> =
        ResponseEntity.status(404).body(mapOf("erro" to (e.message ?: "Não encontrado")))

    @ExceptionHandler(org.springframework.web.bind.MethodArgumentNotValidException::class)
    fun handleValidation(e: org.springframework.web.bind.MethodArgumentNotValidException): ResponseEntity<Map<String, String>> =
        ResponseEntity.badRequest().body(mapOf("erro" to "Parâmetros inválidos"))
}
