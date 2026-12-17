package com.jdcr.hybrid.router

class JsModule(val namespace: String, methods: Map<String, JsHandler>) {
    val methods = methods.toMap()

    init {
        require(namespace.isNotBlank()) { "JS命名空间不能为空" }
        require('.' !in namespace) { "JS命名空间不能包含'.'" }
        for (name in this.methods.keys) {
            require(name.isNotBlank()) {
                "JS方法名不能为空"
            }
            require('.' !in name) {
                "JS方法名不能包含'.': $name"
            }
        }
    }
}
