package com.dndprep.identity.internal;

import com.dndprep.identity.AuthenticatedUser;
import java.io.Serializable;
import java.util.UUID;

public sealed interface AppPrincipal extends Serializable
    permits AppOAuth2Principal, AppOidcPrincipal {

    UUID userId();

    AuthenticatedUser toAuthenticatedUser();
}
