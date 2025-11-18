package com.example.demo.domain

import jakarta.persistence.*

@Entity
@Table(name = "stock")
class Stock(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long? = null,

    @Column(nullable = false)
    val productName: String,

    @Column(nullable = false)
    var quantity: Long
) {
    override fun toString(): String {
        return "Stock(id=$id, productName='$productName', quantity=$quantity)"
    }
}