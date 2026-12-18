package com.shop.common.web;

import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Set;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Every service shares this handler, so each mapping is verified through a real MockMvc round trip. */
class GlobalExceptionHandlerTest {

    record Payload(@NotBlank(message = "name is required") String name, @Min(value = 1, message = "qty must be at least 1") int qty) {}

    @RestController
    static class ProbeController {
        @PostMapping("/probe/validate")
        String validate(@Valid @RequestBody Payload p) { return "ok"; }

        @GetMapping("/probe/api/{kind}")
        String api(@org.springframework.web.bind.annotation.PathVariable String kind) {
            switch (kind) {
                case "bad": throw ApiException.badRequest("BAD", "bad input");
                case "unauth": throw ApiException.unauthorized("UNAUTH", "who are you");
                case "forbidden": throw ApiException.forbidden("FORBIDDEN", "not yours");
                case "missing": throw ApiException.notFound("MISSING", "nothing here");
                case "conflict": throw ApiException.conflict("DUPLICATE", "already exists");
                case "many": throw ApiException.tooMany("SLOW_DOWN", "too many");
                default: return "ok";
            }
        }

        @GetMapping("/probe/denied") String denied() { throw new AccessDeniedException("no"); }
        @GetMapping("/probe/integrity") String integrity() { throw new DataIntegrityViolationException("duplicate key value violates unique constraint secret_idx"); }
        @GetMapping("/probe/constraint") String constraint() { throw new ConstraintViolationException("id: invalid", Set.of()); }
        @GetMapping("/probe/boom") String boom() { throw new IllegalStateException("database password is hunter2"); }
        @GetMapping("/probe/uuid/{id}") String uuid(@org.springframework.web.bind.annotation.PathVariable UUID id) { return id.toString(); }
        @GetMapping("/probe/param") String param(@RequestParam String must) { return must; }
    }

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mvc = MockMvcBuilders.standaloneSetup(new ProbeController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .setValidator(validator)
                .build();
    }

    @Test
    void apiExceptionKeepsItsStatusCodeAndMessage() throws Exception {
        mvc.perform(get("/probe/api/bad")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BAD")).andExpect(jsonPath("$.message").value("bad input"))
                .andExpect(jsonPath("$.status").value(400)).andExpect(jsonPath("$.timestamp").exists());
        mvc.perform(get("/probe/api/unauth")).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTH"));
        mvc.perform(get("/probe/api/forbidden")).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(get("/probe/api/missing")).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MISSING"));
        mvc.perform(get("/probe/api/conflict")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DUPLICATE"));
        mvc.perform(get("/probe/api/many")).andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("SLOW_DOWN"));
    }

    @Test
    void invalidBodyReturnsFieldLevelErrors() throws Exception {
        mvc.perform(post("/probe/validate").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"\",\"qty\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors.name").value("name is required"))
                .andExpect(jsonPath("$.fieldErrors.qty").value("qty must be at least 1"));
    }

    @Test
    void validBodyPassesThrough() throws Exception {
        mvc.perform(post("/probe/validate").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Mug\",\"qty\":2}"))
                .andExpect(status().isOk());
    }

    @Test
    void malformedJsonIsRejectedWithoutLeakingParserDetails() throws Exception {
        mvc.perform(post("/probe/validate").contentType(MediaType.APPLICATION_JSON).content("{not json"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"))
                .andExpect(jsonPath("$.message").value("Malformed JSON request"));
    }

    @Test
    void wrongContentTypeIs415AndWrongMethodIs405() throws Exception {
        mvc.perform(post("/probe/validate").contentType(MediaType.TEXT_PLAIN).content("x"))
                .andExpect(status().isUnsupportedMediaType()).andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
        mvc.perform(post("/probe/denied")).andExpect(status().isMethodNotAllowed()).andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));
    }

    @Test
    void unknownUrlIs404NotAServerError() throws Exception {
        mvc.perform(get("/probe/does-not-exist")).andExpect(status().isNotFound());
    }

    @Test
    void missingRequestParameterIs400() throws Exception {
        mvc.perform(get("/probe/param")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MISSING_PARAMETER"));
    }

    @Test
    void accessDeniedIs403() throws Exception {
        mvc.perform(get("/probe/denied")).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
    }

    @Test
    void databaseIntegrityViolationIs409AndHidesTheConstraintName() throws Exception {
        mvc.perform(get("/probe/integrity")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DATA_CONFLICT"))
                .andExpect(jsonPath("$.message").value("The request conflicts with existing data"));
    }

    @Test
    void constraintViolationIs400() throws Exception {
        mvc.perform(get("/probe/constraint")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void unexpectedErrorIs500AndNeverEchoesTheInternalMessage() throws Exception {
        mvc.perform(get("/probe/boom")).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.message").value("Unexpected server error"));
    }

    @Test
    void invalidUuidInThePathIsAClientErrorNeverA500() throws Exception {
        mvc.perform(get("/probe/uuid/not-a-uuid")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_PARAMETER")).andExpect(jsonPath("$.message").value("Invalid value for 'id'"));
        mvc.perform(get("/probe/uuid/" + UUID.randomUUID())).andExpect(status().isOk());
    }
}
