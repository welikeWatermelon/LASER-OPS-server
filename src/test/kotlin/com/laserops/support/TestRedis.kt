package com.laserops.support

import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit

/**
 * 통합 테스트용 Redis. 아래 순서로 찾는다.
 * 1. 환경변수 TEST_REDIS_PORT가 있으면 localhost의 그 포트 (CI는 Redis 서비스 컨테이너)
 * 2. PATH에 redis-server가 있으면 빈 포트로 직접 띄운다 (테스트 JVM이 끝나면 같이 내린다)
 * 3. 둘 다 없으면 localhost:6379 (infra의 docker compose Redis). 이때는 개발용 데이터와 섞이지 않게 DB 15번을 쓴다
 */
object TestRedis {
    private data class Target(val port: Int, val database: Int)

    private val target: Target by lazy {
        System.getenv("TEST_REDIS_PORT")?.let { Target(it.toInt(), 0) }
            ?: startLocalServer()?.let { Target(it, 0) }
            ?: Target(DEFAULT_PORT, SHARED_REDIS_DATABASE)
    }

    val port: Int get() = target.port
    val database: Int get() = target.database

    private const val DEFAULT_PORT = 6379
    private const val SHARED_REDIS_DATABASE = 15

    private fun startLocalServer(): Int? {
        val binary = System.getenv("PATH").orEmpty().split(File.pathSeparator)
            .flatMap { listOf(File(it, "redis-server"), File(it, "redis-server.exe")) }
            .firstOrNull { it.canExecute() } ?: return null
        val port = ServerSocket(0).use { it.localPort }
        val process = ProcessBuilder(binary.path, "--port", port.toString(), "--save", "", "--appendonly", "no")
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .start()
        Runtime.getRuntime().addShutdownHook(Thread { process.destroy() })
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline) {
            if (runCatching { Socket("localhost", port).close() }.isSuccess) return port
            Thread.sleep(50)
        }
        process.destroy()
        error("테스트용 redis-server가 10초 안에 뜨지 않았습니다")
    }
}
