package com.earhickenbick.gateway.inventory.api;

import com.earhickenbick.gateway.common.chaos.AdminKeyGuard;
import com.earhickenbick.gateway.common.chaos.ChaosEngine;
import com.earhickenbick.gateway.common.chaos.ChaosState;
import com.earhickenbick.gateway.common.chaos.ChaosUpdateRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/chaos")
public class InventoryChaosController {

    private final ChaosEngine chaosEngine;
    private final AdminKeyGuard adminKeyGuard;

    public InventoryChaosController(ChaosEngine chaosEngine, AdminKeyGuard adminKeyGuard) {
        this.chaosEngine = chaosEngine;
        this.adminKeyGuard = adminKeyGuard;
    }

    @GetMapping
    public ChaosState currentState(
            @RequestHeader(value = AdminKeyGuard.HEADER_NAME, required = false) String adminKey) {
        adminKeyGuard.verify(adminKey);
        return chaosEngine.currentState();
    }

    @PutMapping
    public ChaosState updateState(
            @RequestHeader(value = AdminKeyGuard.HEADER_NAME, required = false) String adminKey,
            @Valid @RequestBody ChaosUpdateRequest request) {
        adminKeyGuard.verify(adminKey);
        return chaosEngine.update(request);
    }

    @DeleteMapping
    public ChaosState resetState(
            @RequestHeader(value = AdminKeyGuard.HEADER_NAME, required = false) String adminKey) {
        adminKeyGuard.verify(adminKey);
        return chaosEngine.reset();
    }
}
