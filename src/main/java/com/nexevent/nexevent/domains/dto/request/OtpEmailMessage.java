package com.nexevent.nexevent.domains.dto.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class OtpEmailMessage implements Serializable {
    private String email;
    private String otp;
}
