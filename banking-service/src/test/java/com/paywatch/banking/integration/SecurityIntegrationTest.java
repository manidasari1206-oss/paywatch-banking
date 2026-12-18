package com.paywatch.banking.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paywatch.banking.domain.Account;
import com.paywatch.banking.domain.Role;
import com.paywatch.banking.security.AuthUser;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Login, token checks, and "a customer can only reach their own data". Uses the real filter, controllers and database. */
@AutoConfigureMockMvc
class SecurityIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;

    // ---- login ----

    @Test
    void loginReturnsATokenAndWrongPasswordAndUnknownUserGetTheSameAnswer() throws Exception {
        Account a = newAccount("0");
        String email = customers.get(a.getCustomerId()).getEmail();

        MockHttpServletResponse ok = login(email, TEST_PASSWORD);
        assertThat(ok.getStatus()).isEqualTo(200);
        JsonNode body = json.readTree(ok.getContentAsString());
        assertThat(body.get("token").asText()).isNotBlank();
        assertThat(body.get("tokenType").asText()).isEqualTo("Bearer");
        assertThat(body.get("expiresInSeconds").asLong()).isEqualTo(1800);
        assertThat(body.get("role").asText()).isEqualTo("CUSTOMER");
        assertThat(body.get("customerId").asLong()).isEqualTo(a.getCustomerId());
        assertThat(body.get("displayName").asText()).isEqualTo("Test User");
        // the token is usable
        assertThat(status(get("/api/v1/customers/" + a.getCustomerId() + "/accounts")
                .header("Authorization", "Bearer " + body.get("token").asText()))).isEqualTo(200);

        MockHttpServletResponse wrongPassword = login(email, "not-the-password");
        MockHttpServletResponse unknownUser = login("nobody-" + UUID.randomUUID() + "@test.local", TEST_PASSWORD);
        assertThat(wrongPassword.getStatus()).isEqualTo(401);
        assertThat(unknownUser.getStatus()).isEqualTo(401);
        JsonNode p1 = json.readTree(wrongPassword.getContentAsString());
        JsonNode p2 = json.readTree(unknownUser.getContentAsString());
        assertThat(p1.get("detail").asText()).isEqualTo(p2.get("detail").asText()).isEqualTo("Invalid username or password");
        assertThat(p1.get("reason").asText()).isEqualTo(p2.get("reason").asText());
        assertThat(wrongPassword.getContentType()).startsWith("application/problem+json");
        assertThat(wrongPassword.getContentAsString()).doesNotContain(email);
    }

    // ---- tokens ----

    @Test
    void requestsWithoutAValidTokenAreRefusedWith401() throws Exception {
        assertThat(status(get("/api/v1/customers"))).isEqualTo(401);
        assertThat(status(get("/api/v1/accounts/ACC-1001"))).isEqualTo(401);
        assertThat(status(get("/api/v1/customers").header("Authorization", "Basic abc"))).isEqualTo(401);
        assertThat(status(get("/api/v1/customers").header("Authorization", "Bearer "))).isEqualTo(401);
        assertThat(status(get("/api/v1/customers").header("Authorization", "Bearer not.a.token"))).isEqualTo(401);

        MockHttpServletResponse res = mvc.perform(get("/api/v1/customers")).andReturn().getResponse();
        JsonNode problem = json.readTree(res.getContentAsString());
        assertThat(res.getContentType()).startsWith("application/problem+json");
        assertThat(problem.get("status").asInt()).isEqualTo(401);
        assertThat(problem.get("correlationId").asText()).isNotBlank();
        assertThat(res.getHeader("WWW-Authenticate")).isEqualTo("Bearer");
        // public paths stay public
        assertThat(status(get("/actuator/health"))).isEqualTo(200);
    }

    @Test
    void expiredAndTamperedTokensAreRefused() throws Exception {
        Account a = newAccount("0");
        AuthUser user = new AuthUser(a.getCustomerId(), Role.CUSTOMER, a.getCustomerId());
        String path = "/api/v1/customers/" + a.getCustomerId() + "/accounts";

        String valid = jwtService.issue(user);
        assertThat(status(get(path).header("Authorization", "Bearer " + valid))).isEqualTo(200);

        String expired = jwtService.issue(user, Instant.now().minusSeconds(3600), 1800);
        assertThat(status(get(path).header("Authorization", "Bearer " + expired))).isEqualTo(401);

        // the payload says ADMIN now, the signature is still the old one
        String[] parts = valid.split("\\.");
        String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8)
                .replace("\"CUSTOMER\"", "\"ADMIN\"");
        String forged = parts[0] + "." + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.getBytes(StandardCharsets.UTF_8)) + "." + parts[2];
        assertThat(status(get("/api/v1/customers").header("Authorization", "Bearer " + forged))).isEqualTo(401);

        // an unsigned token ({"alg":"none"}) is not accepted either
        String none = Base64.getUrlEncoder().withoutPadding().encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8))
                + "." + parts[1] + ".";
        assertThat(status(get("/api/v1/customers").header("Authorization", "Bearer " + none))).isEqualTo(401);
    }

    // ---- ownership ----

    @Test
    void aCustomerReadsOwnAccountsButNotSomeoneElsesStatement() throws Exception {
        Account mine = newAccount("50.00");
        Account other = newAccount("70.00");
        String me = customerBearer(mine.getCustomerId());

        assertThat(status(get("/api/v1/customers/" + mine.getCustomerId()).header("Authorization", me))).isEqualTo(200);
        assertThat(status(get("/api/v1/customers/" + mine.getCustomerId() + "/accounts").header("Authorization", me))).isEqualTo(200);
        assertThat(status(get("/api/v1/accounts/" + mine.getAccountNumber() + "/statement").header("Authorization", me))).isEqualTo(200);

        MockHttpServletResponse denied = mvc.perform(get("/api/v1/accounts/" + other.getAccountNumber() + "/statement")
                .header("Authorization", me)).andReturn().getResponse();
        assertThat(denied.getStatus()).isEqualTo(403);
        JsonNode problem = json.readTree(denied.getContentAsString());
        assertThat(problem.get("reason").asText()).isEqualTo("ACCESS_DENIED");
        assertThat(problem.get("correlationId").asText()).isNotBlank();
        assertThat(status(get("/api/v1/customers/" + other.getCustomerId()).header("Authorization", me))).isEqualTo(403);
        assertThat(status(get("/api/v1/customers/" + other.getCustomerId() + "/accounts").header("Authorization", me))).isEqualTo(403);

        // the admin may read both
        String admin = adminBearer();
        assertThat(status(get("/api/v1/accounts/" + mine.getAccountNumber() + "/statement").header("Authorization", admin))).isEqualTo(200);
        assertThat(status(get("/api/v1/accounts/" + other.getAccountNumber() + "/statement").header("Authorization", admin))).isEqualTo(200);
    }

    @Test
    void anotherCustomersAccountShowsOnlyAMinimalViewWithoutBalance() throws Exception {
        Account mine = newAccount("50.00");
        Account other = newAccount("70.00");
        String me = customerBearer(mine.getCustomerId());

        JsonNode own = getJson("/api/v1/accounts/" + mine.getAccountNumber(), me);
        assertThat(new BigDecimal(own.get("balance").asText())).isEqualByComparingTo("50.00");

        JsonNode view = getJson("/api/v1/accounts/" + other.getAccountNumber(), me);
        assertThat(view.get("accountNumber").asText()).isEqualTo(other.getAccountNumber());
        assertThat(view.get("holderName").asText()).isEqualTo("Test User");
        assertThat(view.get("currency").asText()).isEqualTo("USD");
        assertThat(view.has("balance")).isFalse();
        assertThat(view.has("customerId")).isFalse();

        assertThat(getJson("/api/v1/accounts/" + other.getAccountNumber(), adminBearer()).has("balance")).isTrue();
        assertThat(status(get("/api/v1/accounts/ACC-NOPE").header("Authorization", me))).isEqualTo(404);
    }

    @Test
    void aCustomerCanOnlySendMoneyFromOwnAccount() throws Exception {
        Account mine = newAccount("100.00");
        Account other = newAccount("100.00");
        String me = customerBearer(mine.getCustomerId());

        // from someone else's account: refused, and no money moved
        assertThat(transfer(me, other, mine, "10.00").getStatus()).isEqualTo(403);
        assertThat(balanceOf(other)).isEqualByComparingTo("100.00");
        assertThat(balanceOf(mine)).isEqualByComparingTo("100.00");
        // from an account that does not exist: also refused (ownership cannot be shown)
        assertThat(transferBody(me, "ACC-NOPE", mine.getAccountNumber(), "1.00").getStatus()).isEqualTo(403);

        // from own account to anybody: fine
        assertThat(transfer(me, mine, other, "10.00").getStatus()).isEqualTo(201);
        assertThat(balanceOf(mine)).isEqualByComparingTo("90.00");
        assertThat(balanceOf(other)).isEqualByComparingTo("110.00");

        // the admin may send from any account
        assertThat(transfer(adminBearer(), other, mine, "5.00").getStatus()).isEqualTo(201);
    }

    @Test
    void adminOnlyEndpointsRefuseCustomers() throws Exception {
        Account mine = newAccount("10.00");
        String me = customerBearer(mine.getCustomerId());
        String body = "{\"fullName\":\"X\",\"email\":\"x-" + UUID.randomUUID() + "@test.local\",\"initialPassword\":\"password-123\"}";

        assertThat(status(get("/api/v1/customers").header("Authorization", me))).isEqualTo(403);
        assertThat(status(get("/api/v1/transfers").header("Authorization", me))).isEqualTo(403);
        assertThat(status(get("/api/v1/ledger/trial-balance").header("Authorization", me))).isEqualTo(403);
        assertThat(status(post("/api/v1/customers").header("Authorization", me)
                .contentType(MediaType.APPLICATION_JSON).content(body))).isEqualTo(403);
        assertThat(status(post("/api/v1/accounts/" + mine.getAccountNumber() + "/deposits").header("Authorization", me)
                .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":1000}"))).isEqualTo(403);
        assertThat(balanceOf(mine)).isEqualByComparingTo("10.00");

        assertThat(status(get("/api/v1/customers").header("Authorization", adminBearer()))).isEqualTo(200);
        assertThat(status(get("/api/v1/transfers").header("Authorization", adminBearer()))).isEqualTo(200);
    }

    // ---- admin creates customers and accounts ----

    @Test
    void adminCreatesACustomerWhoCanThenLogInAndDuplicateEmailsAreRejected() throws Exception {
        String email = "new-" + UUID.randomUUID() + "@test.local";
        String body = "{\"name\":\"Nora New\",\"email\":\"" + email.toUpperCase() + "\",\"initialPassword\":\"fresh-password-1\"}";

        MockHttpServletResponse created = mvc.perform(post("/api/v1/customers").header("Authorization", adminBearer())
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse();
        assertThat(created.getStatus()).isEqualTo(201);
        long id = json.readTree(created.getContentAsString()).get("id").asLong();
        assertThat(created.getContentAsString()).doesNotContain("fresh-password-1");

        MockHttpServletResponse in = login(email, "fresh-password-1");
        assertThat(in.getStatus()).isEqualTo(200);
        JsonNode login = json.readTree(in.getContentAsString());
        assertThat(login.get("customerId").asLong()).isEqualTo(id);
        assertThat(login.get("displayName").asText()).isEqualTo("Nora New");
        assertThat(login(email, "wrong-password-1").getStatus()).isEqualTo(401);

        assertThat(mvc.perform(post("/api/v1/customers").header("Authorization", adminBearer())
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse().getStatus()).isEqualTo(409);
        // too short a password is a validation error, and no customer is created
        assertThat(status(post("/api/v1/customers").header("Authorization", adminBearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"fullName\":\"Y\",\"email\":\"y-" + UUID.randomUUID() + "@test.local\",\"initialPassword\":\"short\"}")))
                .isEqualTo(400);
    }

    @Test
    void aCustomerWithTwoAccountsSeesBothAndTheAdminCanFundANewOne() throws Exception {
        Account first = newAccount("20.00");
        long customerId = first.getCustomerId();
        String admin = adminBearer();

        // admin opens a second account and funds it through the normal cash deposit
        MockHttpServletResponse res = mvc.perform(post("/api/v1/customers/" + customerId + "/accounts")
                .header("Authorization", admin).contentType(MediaType.APPLICATION_JSON)
                .content("{\"currency\":\"USD\",\"initialDeposit\":75.50}")).andReturn().getResponse();
        assertThat(res.getStatus()).isEqualTo(201);
        JsonNode second = json.readTree(res.getContentAsString());
        assertThat(new BigDecimal(second.get("balance").asText())).isEqualByComparingTo("75.50");
        // the deposit is in the account's statement: DEPOSIT, balanced entry
        JsonNode statement = getJson("/api/v1/accounts/" + second.get("accountNumber").asText() + "/statement", admin);
        assertThat(statement.get("content").size()).isEqualTo(1);
        assertThat(statement.get("content").get(0).get("entryType").asText()).isEqualTo("DEPOSIT");

        // the customer opens one more themself (balance 0), but may not fund it
        String me = customerBearer(customerId);
        MockHttpServletResponse own = mvc.perform(post("/api/v1/customers/" + customerId + "/accounts")
                .header("Authorization", me).contentType(MediaType.APPLICATION_JSON)
                .content("{\"currency\":\"USD\"}")).andReturn().getResponse();
        assertThat(own.getStatus()).isEqualTo(201);
        assertThat(new BigDecimal(json.readTree(own.getContentAsString()).get("balance").asText())).isEqualByComparingTo("0");
        assertThat(status(post("/api/v1/customers/" + customerId + "/accounts").header("Authorization", me)
                .contentType(MediaType.APPLICATION_JSON).content("{\"currency\":\"USD\",\"initialDeposit\":999}"))).isEqualTo(403);
        // nor open one for somebody else
        Account stranger = newAccount("0");
        assertThat(status(post("/api/v1/customers/" + stranger.getCustomerId() + "/accounts").header("Authorization", me)
                .contentType(MediaType.APPLICATION_JSON).content("{\"currency\":\"USD\"}"))).isEqualTo(403);
        // a bad amount leaves no empty account behind
        int before = getJson("/api/v1/customers/" + customerId + "/accounts", admin).size();
        assertThat(status(post("/api/v1/customers/" + customerId + "/accounts").header("Authorization", admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"currency\":\"USD\",\"initialDeposit\":-5}"))).isEqualTo(422);
        assertThat(getJson("/api/v1/customers/" + customerId + "/accounts", admin).size()).isEqualTo(before);

        JsonNode list = getJson("/api/v1/customers/" + customerId + "/accounts", me);
        assertThat(list.size()).isEqualTo(3);
        assertThat(list.get(0).get("accountNumber").asText()).isEqualTo(first.getAccountNumber());
    }

    // ---- helpers ----

    private MockHttpServletResponse login(String username, String password) throws Exception {
        return mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"%s\",\"password\":\"%s\"}".formatted(username, password))).andReturn().getResponse();
    }

    private MockHttpServletResponse transfer(String bearer, Account from, Account to, String amount) throws Exception {
        return transferBody(bearer, from.getAccountNumber(), to.getAccountNumber(), amount);
    }

    private MockHttpServletResponse transferBody(String bearer, String from, String to, String amount) throws Exception {
        return mvc.perform(post("/api/v1/transfers").header("Authorization", bearer)
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"fromAccount\":\"%s\",\"toAccount\":\"%s\",\"amount\":%s}".formatted(from, to, amount)))
                .andReturn().getResponse();
    }

    private int status(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request).andReturn().getResponse().getStatus();
    }

    private JsonNode getJson(String url, String bearer) throws Exception {
        MockHttpServletResponse res = mvc.perform(get(url).header("Authorization", bearer)).andReturn().getResponse();
        assertThat(res.getStatus()).as(url).isEqualTo(200);
        return json.readTree(res.getContentAsString());
    }
}
