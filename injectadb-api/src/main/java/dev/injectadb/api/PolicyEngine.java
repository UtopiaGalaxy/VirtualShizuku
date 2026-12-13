package dev.injectadb.api;

/**
 * Privacy policy gate. Every bus operation is checked here first and
 * audited, so VirtualShizuku can never become a bypass around the
 * container's privacy scopes.
 */
public interface PolicyEngine {

    enum Decision { ALLOW, DENY, CONFIRM_WITH_USER }

    Decision check(String requestingPackage, Capability capability, String detail);

    void audit(String requestingPackage, Capability capability, String detail, Decision decision);
}
