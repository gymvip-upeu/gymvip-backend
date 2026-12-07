package com.gymvip.dto;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.gymvip.config.json.StrictIntegerDeserializer;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import java.util.UUID;

/** Counter orders accept identities and quantities only; prices and cash status are authoritative. */
public record SupplementPosRequest(@NotNull UUID requestId,@NotNull UUID clientId,
        @NotEmpty @Size(max=50) List<@NotNull @Valid Item> items,@Size(max=500) String customerNotes){
    public record Item(@NotNull UUID supplementId,@Min(1) @Max(20)
            @JsonDeserialize(using = StrictIntegerDeserializer.class) int quantity){}
}
