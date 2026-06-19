package com.xadrezonline.config

import com.xadrezonline.usuario.Usuario
import com.xadrezonline.usuario.UsuarioRepository
import org.springframework.boot.CommandLineRunner
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Component

@Component
class DataInitializer(
    private val usuarioRepository: UsuarioRepository,
    private val passwordEncoder: PasswordEncoder
) : CommandLineRunner {

    override fun run(vararg args: String?) {
        val emailBase = "admin@email.com"
        if (!usuarioRepository.existsByEmail(emailBase)) {
            val usuarioBase = Usuario(
                email = emailBase,
                senhaHash = passwordEncoder.encode("123456")
            )
            usuarioRepository.save(usuarioBase)
            println("Usuário base criado automaticamente: $emailBase / 123456")
        }
    }
}
