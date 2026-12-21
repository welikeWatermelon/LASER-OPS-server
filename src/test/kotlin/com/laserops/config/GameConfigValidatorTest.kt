package com.laserops.config

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.api.Test
import tools.jackson.databind.node.JsonNodeFactory
import java.time.Instant

class GameConfigValidatorTest {

    private val weapon = WeaponStat("BASIC", "기본", damage = 100, rpm = 300, magazineSize = 30, reloadMs = 1500)
    private val enemy = EnemyStat("DUMMY", "연습용 적", hp = 100, radiusM = 0.3)
    private val valid = GameConfig(
        version = 1,
        publishedAt = Instant.parse("2026-12-21T00:00:00Z"),
        weapons = listOf(weapon),
        enemies = listOf(enemy),
        stages = JsonNodeFactory.instance.arrayNode(),
    )

    @Test
    fun `계약 규칙을 지키면 문제 없음`() {
        assertThat(GameConfigValidator.problems(valid)).isEmpty()
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("broken")
    fun `규칙을 어기면 문제를 알려준다`(case: String, edit: (GameConfig) -> GameConfig) {
        assertThat(GameConfigValidator.problems(edit(valid))).isNotEmpty()
    }

    companion object {
        private val w = WeaponStat("BASIC", "기본", 100, 300, 30, 1500)
        private val e = EnemyStat("DUMMY", "연습용 적", 100, 0.3)

        @JvmStatic
        fun broken(): List<Array<Any>> = listOf(
            case("version 0") { it.copy(version = 0) },
            case("무기 없음") { it.copy(weapons = emptyList()) },
            case("적 없음") { it.copy(enemies = emptyList()) },
            case("stages가 객체") { it.copy(stages = JsonNodeFactory.instance.objectNode()) },
            case("데미지 0") { it.copy(weapons = listOf(w.copy(damage = 0))) },
            case("재장전 음수") { it.copy(weapons = listOf(w.copy(reloadMs = -1))) },
            case("무기 이름 빈칸") { it.copy(weapons = listOf(w.copy(name = " "))) },
            case("무기 코드 중복") { it.copy(weapons = listOf(w, w.copy(name = "또 기본"))) },
            case("적 hp 0") { it.copy(enemies = listOf(e.copy(hp = 0))) },
            case("반지름 0") { it.copy(enemies = listOf(e.copy(radiusM = 0.0))) },
            case("반지름 NaN") { it.copy(enemies = listOf(e.copy(radiusM = Double.NaN))) },
            case("적 코드 소문자") { it.copy(enemies = listOf(e.copy(code = "dummy"))) },
            case("적 점수 0") { it.copy(enemies = listOf(e.copy(points = 0))) },
            case("적 점수 너무 큼") { it.copy(enemies = listOf(e.copy(points = 100_001))) },
            case("모르는 역할") { it.copy(enemies = listOf(e.copy(role = "NINJA"))) },
            case("속도 0") { it.copy(enemies = listOf(e.copy(speedMps = 0.0))) },
            case("멈추는 거리 6m") { it.copy(enemies = listOf(e.copy(stopDistanceM = 6.0))) },
            case("공격 간격 너무 짧음") { it.copy(enemies = listOf(e.copy(attackEveryMs = 100))) },
            case("피해 101") { it.copy(enemies = listOf(e.copy(attackDamage = 101))) },
            case("경고가 간격보다 김") { it.copy(enemies = listOf(e.copy(attackEveryMs = 1000, attackWarnMs = 1001))) },
            case("랭킹에 나올 적 없음") { it.copy(enemies = listOf(e.copy(rankingWeight = 0))) },
        )

        private fun case(name: String, edit: (GameConfig) -> GameConfig): Array<Any> = arrayOf(name, edit)
    }
}
