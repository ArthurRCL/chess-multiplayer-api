package com.xadrezonline.partida

import com.fasterxml.jackson.databind.ObjectMapper
import com.xadrezonline.movimento.MovimentoRepository
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.web.client.RestClient
import java.util.UUID

/**
 * Serviço responsável por gerar relatórios de desempenho estruturados usando Groq (LLaMA 3).
 * Gratuito, sem billing obrigatório. Documentação: https://console.groq.com/docs/openai
 */
@Service
class GeminiService(
    private val partidaRepository: PartidaRepository,
    private val movimentoRepository: MovimentoRepository,
    private val objectMapper: ObjectMapper
) {
    @Value("\${gemini.api-key:}")
    private lateinit var apiKey: String

    private val restClient = RestClient.create()
    private val groqUrl = "https://api.groq.com/openai/v1/chat/completions"
    private val model = "llama-3.1-8b-instant"

    @Suppress("UNCHECKED_CAST")
    fun gerarRelatorio(partidaId: UUID): Map<String, Any> {
        if (apiKey.isBlank()) {
            throw IllegalStateException("A chave da API não está configurada no servidor.")
        }

        val partida = partidaRepository.findById(partidaId)
            .orElseThrow { NoSuchElementException("Partida não encontrada: $partidaId") }

        if (partida.status != StatusPartida.FINALIZADA) {
            throw IllegalStateException("O relatório só pode ser gerado após o término da partida.")
        }

        val movimentos = movimentoRepository.findByPartidaIdOrderByTimestampAsc(partidaId)
        val listaMovimentos = movimentos.joinToString(", ") { it.notacaoAlgebrica }
        val totalMovimentos = movimentos.size

        val resultado = when {
            partida.vencedor == null -> "Empate"
            partida.vencedor!!.email == partida.jogadorBrancas.email -> "Vitória das Brancas"
            else -> "Vitória das Negras"
        }

        val prompt = """
            Você é um treinador de xadrez especialista. Analise a partida abaixo e retorne APENAS um objeto JSON válido, sem texto extra, sem markdown, sem blocos de código.

            DADOS DA PARTIDA:
            - Brancas: Jogador de Brancas
            - Negras: Jogador de Negras
            - Resultado: $resultado
            - Total de movimentos: $totalMovimentos
            - Movimentos: $listaMovimentos

            Retorne EXATAMENTE este JSON preenchido (sem os colchetes nas respostas):
            {"abertura":"[nome da abertura ou Abertura Livre]","visao_geral":"[máx 70 palavras, tom motivador]","nota_brancas":[1-10],"analise_brancas":"[máx 50 palavras]","dicas_brancas":["[dica curta 1]","[dica curta 2]","[dica curta 3]"],"nota_negras":[1-10],"analise_negras":"[máx 50 palavras]","dicas_negras":["[dica curta 1]","[dica curta 2]","[dica curta 3]"]}
        """.trimIndent()

        val rawText = chamarGroq(prompt)
        return parseJson(rawText)
    }

    @Suppress("UNCHECKED_CAST")
    private fun parseJson(rawText: String): Map<String, Any> {
        return try {
            val cleaned = rawText.trim()
                .removePrefix("```json").removePrefix("```")
                .removeSuffix("```").trim()
            val start = cleaned.indexOf('{')
            val end = cleaned.lastIndexOf('}')
            val jsonStr = if (start >= 0 && end > start) cleaned.substring(start, end + 1) else cleaned
            objectMapper.readValue(jsonStr, Map::class.java) as Map<String, Any>
        } catch (e: Exception) {
            println("Erro ao fazer parse do JSON: \${e.message}")
            println("JSON Recebido: \$rawText")
            mapOf(
                "abertura" to "Não identificada",
                "visao_geral" to rawText,
                "nota_brancas" to 5,
                "analise_brancas" to "",
                "dicas_brancas" to emptyList<String>(),
                "nota_negras" to 5,
                "analise_negras" to "",
                "dicas_negras" to emptyList<String>()
            )
        }
    }

    private fun chamarGroq(prompt: String): String {
        val requestBody = mapOf(
            "model" to model,
            "messages" to listOf(mapOf("role" to "user", "content" to prompt)),
            "temperature" to 0.3,
            "max_tokens" to 800,
            "response_format" to mapOf("type" to "json_object")
        )

        val response = restClient.post()
            .uri(groqUrl)
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer $apiKey")
            .body(requestBody)
            .retrieve()
            .onStatus({ it.isError }) { _, clientResponse ->
                val status = clientResponse.statusCode.value()
                val body = try { clientResponse.body.bufferedReader().readText() } catch (e: Exception) { "" }
                throw IllegalStateException("GEMINI_HTTP_${status}: $body")
            }
            .body(Map::class.java)
            ?: throw IllegalStateException("Resposta vazia da API do Groq.")

        @Suppress("UNCHECKED_CAST")
        val choices = response["choices"] as? List<Map<String, Any>>
            ?: throw IllegalStateException("Formato inesperado do Groq.")

        @Suppress("UNCHECKED_CAST")
        val message = (choices.firstOrNull()
            ?: throw IllegalStateException("Sem resposta"))["message"] as? Map<String, Any>
            ?: throw IllegalStateException("Campo 'message' ausente.")

        return message["content"] as? String
            ?: throw IllegalStateException("Texto ausente na resposta do Groq.")
    }
}
