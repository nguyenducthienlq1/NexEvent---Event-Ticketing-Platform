package com.nexevent.nexevent.domains.dto.response;

import com.nexevent.nexevent.domains.dto.request.ResLoginDTO;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AuthResultDTO {
    private ResLoginDTO loginResponse;
    private String refreshToken;
}