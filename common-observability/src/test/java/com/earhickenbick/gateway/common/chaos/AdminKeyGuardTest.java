package com.earhickenbick.gateway.common.chaos;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AdminKeyGuardTest {

    @Test
    void rejectsWhenNotConfigured() {
        AdminKeyGuard guard = new AdminKeyGuard("");
        assertThatThrownBy(() -> guard.verify("any"))
                .isInstanceOf(AdminUnauthorizedException.class)
                .extracting("httpStatus").isEqualTo(403);
    }

    @Test
    void rejectsMissingHeaderWith401() {
        AdminKeyGuard guard = new AdminKeyGuard("secret-token");
        assertThatThrownBy(() -> guard.verify(null))
                .isInstanceOf(AdminUnauthorizedException.class)
                .extracting("httpStatus").isEqualTo(401);
    }

    @Test
    void rejectsWrongHeaderWith403() {
        AdminKeyGuard guard = new AdminKeyGuard("secret-token");
        assertThatThrownBy(() -> guard.verify("wrong-token"))
                .isInstanceOf(AdminUnauthorizedException.class)
                .extracting("httpStatus").isEqualTo(403);
    }

    @Test
    void acceptsMatchingHeader() {
        AdminKeyGuard guard = new AdminKeyGuard("secret-token");
        assertThatCode(() -> guard.verify("secret-token")).doesNotThrowAnyException();
    }
}
