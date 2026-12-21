package com.laserops.support

import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit

/**
 * 통합 테스트용 Redis. 아래 순서로 찾는다.
 * 1. 환경변수 TEST_REDIS_PORT가 있으면 localhost의 그 포트 (CI는 Redis 서비스 컨테이너)
 * 2. PATH에 redis-server가 있으면 빈 포트로 직접 띄운다 (테스트 JVM이 끝나면 같이 내린다)
 * 3. 둘 다 없으면 localhost:6379 (infra의 docker compose Redis)
 */
object TestRedis {
    val port: Int by lazy { System.getenv("TEST_REDIS_PORT")?.toInt() ?: startLocalServer() ?: DEFAULT_PORT }

    private const val DEFAULT_PORT = 6379

    private fun startLocalServer(): Int? {
        val binary = System.getenv("PATH").orEmpty().split(File.pathSeparator)
            .map { File(it, "redis-server") }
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
