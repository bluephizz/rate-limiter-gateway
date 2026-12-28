package com.bluephizz.backend;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.reactive.WebFluxTest;
import org.springframework.test.web.reactive.server.WebTestClient;

@WebFluxTest(BackendController.class)
class BackendControllerTest {

    @Autowired
    private WebTestClient webTestClient;

    @Test
    void ordersEndpointResponds() {
        webTestClient.get()
                .uri("/api/v1/orders")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.route").isEqualTo("orders");
    }

    @Test
    void searchEndpointResponds() {
        webTestClient.get()
                .uri("/api/v1/search")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.route").isEqualTo("search");
    }
}
