package cz.fit.cvut.seatlock.controller;

import cz.fit.cvut.seatlock.domain.enums.Role;
import cz.fit.cvut.seatlock.domain.enums.AuctionBidType;
import cz.fit.cvut.seatlock.dto.*;
import cz.fit.cvut.seatlock.exception.AccountBannedException;
import cz.fit.cvut.seatlock.security.*;
import cz.fit.cvut.seatlock.service.AuctionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(AuctionController.class)
@Import({SecurityConfig.class, JWTAuthenticationFilter.class, JWTUtils.class})
@TestPropertySource(properties = "security.jwt.secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")
class AuctionHttpTest {
    @Autowired MockMvc mvc;
    @Autowired JWTUtils jwt;
    @MockitoBean AuctionService service;
    @MockitoBean cz.fit.cvut.seatlock.service.AuctionPaymentCommands payments;
    @MockitoBean SeatlockUserDetailsService users;
    private final UUID user = UUID.randomUUID(), auction = UUID.randomUUID(), ticket = UUID.randomUUID();
    private String bearer() {
        var details = new SeatlockUserDetails(user, "user@example.invalid", "unused", List.of(Role.ROLE_CUSTOMER), false);
        when(users.loadUserByUsername(details.getUsername())).thenReturn(details);
        return "Bearer " + jwt.generateToken(details);
    }
    @Test void catalogAndAnonymizedHistoryArePublicButPersonalRoutesAndMutationsRequireAuthentication() throws Exception {
        when(service.list(isNull(), eq("all"), isNull(), isNull(), eq(""), eq("endsAt"), eq(0), eq(20), eq(AuctionFilters.NONE)))
                .thenReturn(new AuctionPage<>(List.of(), 0, 0, 20));
        when(service.history(auction, null, 0, 20)).thenReturn(new AuctionPage<>(List.of(), 0, 0, 20));
        mvc.perform(get("/api/auctions")).andExpect(status().isOk()).andExpect(jsonPath("$.items").isArray());
        mvc.perform(get("/api/auctions/{id}", auction)).andExpect(status().isOk());
        mvc.perform(get("/api/auctions/{id}/bids", auction)).andExpect(status().isOk());
        for (String personal : List.of("/mine", "/participating", "/my-tickets", "/eligibility", "/notifications", "/won", "/awaiting-payment", "/sales-history", "/history")) mvc.perform(get("/api/auctions" + personal))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        mvc.perform(post("/api/auctions").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auctions/{id}/bids", auction)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auctions/{id}/cancel", auction)).andExpect(status().isUnauthorized());
    }
    @Test void personalViewsUsePrincipalAndFiltersAreBoundWithoutTakingUserIdFromRequest() throws Exception {
        mvc.perform(get("/api/auctions/mine").header("Authorization", bearer()).param("userId", UUID.randomUUID().toString())
                .param("q", "Jazz").param("status", "ACTIVE").param("page", "2").param("size", "5").param("sort", "priceAsc"))
                .andExpect(status().isOk());
        verify(service).list(user, "mine", cz.fit.cvut.seatlock.domain.enums.AuctionStatus.ACTIVE, null, "Jazz", "priceAsc", 2, 5, AuctionFilters.NONE);
        mvc.perform(get("/api/auctions/participating").header("Authorization", bearer())).andExpect(status().isOk());
        verify(service).list(user, "participating", null, null, "", "endsAt", 0, 20, AuctionFilters.NONE);
    }

    @Test void marketplaceFiltersBindExactDatesAndDecimalsAndOptionsArePublic() throws Exception {
        when(service.filterOptions()).thenReturn(new AuctionFilterOptions(List.of("Brno", "Prague"), List.of("Music")));
        mvc.perform(get("/api/auctions/filters")).andExpect(status().isOk())
                .andExpect(jsonPath("$.cities[0]").value("Brno")).andExpect(jsonPath("$.categories[0]").value("Music"))
                .andExpect(header().string("Cache-Control", "private, no-store"));
        mvc.perform(get("/api/auctions").param("q","jazz").param("city","Brno").param("category","Music")
                .param("eventDateFrom","2027-01-01").param("eventDateTo","2027-01-31")
                .param("minPrice","1.000000000000000000001").param("maxPrice","999").param("sort","priceDesc")
                .param("page","3").param("size","7")).andExpect(status().isOk());
        verify(service).list(null,"all",null,null,"jazz","priceDesc",3,7,
                new AuctionFilters("Brno","Music",java.time.LocalDate.of(2027,1,1),java.time.LocalDate.of(2027,1,31),
                        new BigDecimal("1.000000000000000000001"),new BigDecimal("999")));
        mvc.perform(get("/api/auctions").param("eventDateFrom","tomorrow")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/auctions").param("maxPrice","NaN")).andExpect(status().isBadRequest());
    }

    @Test void allSixPersonalSectionsUseOnlyAuthenticatedPrincipalAndDisallowSharedCaching() throws Exception {
        String token = bearer();
        for (String scope : List.of("mine","participating","won","awaiting-payment","sales-history","history")) {
            mvc.perform(get("/api/auctions/" + scope).header("Authorization",token)
                    .param("userId",UUID.randomUUID().toString()).param("page","1").param("size","3"))
                    .andExpect(status().isOk()).andExpect(header().string("Cache-Control","private, no-store"));
            verify(service).list(user,scope,null,null,"","endsAt",1,3,AuctionFilters.NONE);
        }
    }

    @Test void privateLimitRoutesRequireAuthenticationAndKeysAndBindOnlyThePrincipal() throws Exception {
        String path = "/api/auctions/{id}/auto-bid";
        mvc.perform(get(path, auction)).andExpect(status().isUnauthorized());
        mvc.perform(put(path, auction)).andExpect(status().isUnauthorized());
        mvc.perform(delete(path, auction)).andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
        String token = bearer();
        UUID key = UUID.randomUUID(), stranger = UUID.randomUUID();
        String amount = "623.456789012345678901234567890";
        String body = "{\"userId\":\"" + stranger + "\", \"maximumAmount\":\"" + amount + "\"}";
        var setting = new AutoBidResponse(auction, true, new BigDecimal(amount), java.time.Instant.EPOCH);
        when(service.myAutoBid(user, auction)).thenReturn(setting);
        when(service.setAutoBid(user, key, auction, new SetAutoBidRequest(new BigDecimal(amount)))).thenReturn(setting);
        when(service.disableAutoBid(user, key, auction)).thenReturn(new AutoBidResponse(auction, false, null, java.time.Instant.EPOCH));
        mvc.perform(get(path, auction).header("Authorization", token).param("userId", stranger.toString()))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(jsonPath("$.active").value(true)).andExpect(jsonPath("$.maximumAmount").value(amount))
                .andExpect(jsonPath("$.userId").doesNotExist());
        mvc.perform(put(path, auction).header("Authorization", token).header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.maximumAmount").value(amount))
                .andExpect(header().string("Cache-Control", "private, no-store"));
        mvc.perform(delete(path, auction).header("Authorization", token).header("Idempotency-Key", key)
                        .param("userId", stranger.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.active").value(false))
                .andExpect(jsonPath("$.maximumAmount").value(org.hamcrest.Matchers.nullValue()));
        mvc.perform(put(path, auction).header("Authorization", token).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
        mvc.perform(delete(path, auction).header("Authorization", token)).andExpect(status().isBadRequest());
        for (String invalid : List.of("{}", "{\"maximumAmount\":0}", "{\"maximumAmount\":-1}", "{\"maximumAmount\":\"NaN\"}")) {
            mvc.perform(put(path, auction).header("Authorization", token).header("Idempotency-Key", key)
                    .contentType(MediaType.APPLICATION_JSON).content(invalid)).andExpect(status().isBadRequest());
        }
    }

    @Test void automaticBiddingPreflightAndPersonalizedReadsDisallowSharedCaching() throws Exception {
        for (String method : List.of("GET", "PUT", "DELETE")) {
            mvc.perform(options("/api/auctions/{id}/auto-bid", auction).header("Origin", "http://localhost:3000")
                    .header("Access-Control-Request-Method", method)
                    .header("Access-Control-Request-Headers", "authorization,idempotency-key,content-type"))
                    .andExpect(status().isOk()).andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:3000"))
                    .andExpect(header().string("Access-Control-Allow-Methods", org.hamcrest.Matchers.containsString(method)));
        }
        mvc.perform(get("/api/auctions/{id}", auction).header("Authorization", bearer()))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "private, no-store"));
    }
    @Test void creationAndBidsValidateKeysBodiesAndIgnoreClientCalculatedPrices() throws Exception {
        String token = bearer(); UUID key = UUID.randomUUID();
        mvc.perform(post("/api/auctions").header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"ticketId\":\"" + ticket + "\",\"durationSeconds\":300}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(post("/api/auctions").header("Authorization", token).header("Idempotency-Key", "bad-key")
                .contentType(MediaType.APPLICATION_JSON).content("{}")) .andExpect(status().isBadRequest());
        mvc.perform(post("/api/auctions").header("Authorization", token).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("{\"ticketId\":\"" + ticket + "\",\"durationSeconds\":0}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/auctions").header("Authorization", token).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("{\"ticketId\":\"" + ticket + "\",\"durationSeconds\":300,\"startingPrice\":1,\"sellerId\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isCreated());
        verify(service).create(user, key, new CreateAuctionRequest(ticket, 300L));
        mvc.perform(post("/api/auctions/{id}/bids", auction).header("Authorization", token).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":-1}")) .andExpect(status().isBadRequest());
        mvc.perform(post("/api/auctions/{id}/bids", auction).header("Authorization", token).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":450.1234567890123456789}")) .andExpect(status().isCreated());
        verify(service).bid(user, key, auction, new PlaceAuctionBidRequest(new BigDecimal("450.1234567890123456789")));
    }
    @Test void bannedAccountErrorsArePrivateAndThereIsNoPublicPaymentSuccessOrBidRetractionRoute() throws Exception {
        String token = bearer(); UUID key = UUID.randomUUID();
        when(service.bid(eq(user), eq(key), eq(auction), any())).thenThrow(new AccountBannedException());
        mvc.perform(post("/api/auctions/{id}/bids", auction).header("Authorization", token).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":450}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCOUNT_BANNED"))
                .andExpect(jsonPath("$.reason").doesNotExist());
        mvc.perform(post("/api/auctions/{id}/complete", auction).header("Authorization", token)).andExpect(status().isNotFound());
        mvc.perform(post("/api/auctions/{id}/buy-now", auction).header("Authorization", token)).andExpect(status().isBadRequest());
        mvc.perform(delete("/api/auctions/{id}/bids/{bid}", auction, UUID.randomUUID()).header("Authorization", token)).andExpect(status().isNotFound());
    }
    @Test void ticketPickerUsesOnlyTheAuthenticatedOwnerIncludingExactTicketSelection() throws Exception {
        mvc.perform(get("/api/auctions/my-tickets").header("Authorization", bearer())
                .param("ticketId", ticket.toString()).param("userId", UUID.randomUUID().toString()).param("page", "0").param("size", "10"))
                .andExpect(status().isOk());
        verify(service).myTickets(user, 0, 10, ticket);
    }
    @Test void localPaymentAndReservationRoutesUseOnlyPrincipalKeyAndCurrentReservationToken() throws Exception {
        String token=bearer();UUID key=UUID.randomUUID(),reservation=UUID.randomUUID();
        for(String suffix:List.of("/buy-now","/buy-now/cancel","/pay"))
            mvc.perform(post("/api/auctions/"+auction+suffix).header("Idempotency-Key",key)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auctions/{id}/buy-now",auction).header("Authorization",token).header("Idempotency-Key",key)).andExpect(status().isOk());
        verify(service).reserveBuyNow(user,key,auction);
        String body="{\"reservationId\":\""+reservation+"\",\"amount\":\"1\",\"userId\":\""+UUID.randomUUID()+"\"}";
        mvc.perform(post("/api/auctions/{id}/pay",auction).header("Authorization",token).header("Idempotency-Key",key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());
        verify(payments).pay(user,key,auction,new AuctionPaymentRequest(reservation));
        mvc.perform(post("/api/auctions/{id}/buy-now/cancel",auction).header("Authorization",token).header("Idempotency-Key",key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());
        verify(service).cancelBuyNow(user,key,auction,new AuctionPaymentRequest(reservation));
        mvc.perform(post("/api/auctions/{id}/pay",auction).header("Authorization",token)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/auctions/eligibility").header("Authorization",token)).andExpect(status().isOk());verify(service).eligibility(user);
        mvc.perform(get("/api/auctions/notifications").header("Authorization",token).param("userId",UUID.randomUUID().toString())).andExpect(status().isOk());
        verify(service).notifications(user,0,20);
    }

    @Test void decimalJsonPreservesTinyAndHighPrecisionAmountsAsPlainStrings() {
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        var tiny = new AuctionBidResponse(UUID.randomUUID(), auction, new BigDecimal("1E-20"), java.time.Instant.EPOCH, false, AuctionBidType.AUTOMATIC);
        org.assertj.core.api.Assertions.assertThat(mapper.writeValueAsString(tiny)).contains("\"amount\":\"0.00000000000000000001\"");
    }
    @Test void corsAllowsIdempotencyHeaderForTheExistingFrontendOrigin() throws Exception {
        mvc.perform(options("/api/auctions").header("Origin", "http://localhost:3000")
                .header("Access-Control-Request-Method", "POST").header("Access-Control-Request-Headers", "idempotency-key,content-type"))
                .andExpect(status().isOk()).andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:3000"))
                .andExpect(header().string("Access-Control-Allow-Headers", "idempotency-key, content-type"));
    }
}
