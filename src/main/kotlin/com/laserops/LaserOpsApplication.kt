package com.laserops

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

@SpringBootApplication
class LaserOpsApplication

fun main(args: Array<String>) {
    runApplication<LaserOpsApplication>(*args)
}
