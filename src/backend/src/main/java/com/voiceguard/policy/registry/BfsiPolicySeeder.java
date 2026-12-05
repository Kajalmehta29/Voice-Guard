package com.voiceguard.policy.registry;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * Idempotently seeds the baseline BFSI Lending & Collections safety and compliance policies.
 */
@Component
public class BfsiPolicySeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(BfsiPolicySeeder.class);

    private final PolicyRegistryService registryService;

    public BfsiPolicySeeder(PolicyRegistryService registryService) {
        this.registryService = registryService;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<PolicyRegistryService.CreatePolicyRequest> defaults = List.of(
                new PolicyRegistryService.CreatePolicyRequest(
                        "BFSI_LOAN_APPROVAL_GUARANTEE",
                        "Prohibited Loan Approval Guarantee",
                        "SALES_COMPLIANCE",
                        PolicySeverity.CRITICAL,
                        TargetSpeaker.AGENT,
                        EvaluationMode.HYBRID,
                        Map.of(
                                "ruleType", "PROHIBITED_PATTERNS",
                                "patterns", List.of(
                                        "\\b100%\\s+guaranteed\\b",
                                        "\\bguaranteed\\s+(?:loan\\s+)?approval\\b",
                                        "\\bapproval\\s+is\\s+(?:100%\\s+)?(?:guaranteed|assured|confirmed\\s+without\\s+verification)\\b",
                                        "\\bdefinitely\\s+approved\\s+without\\s+(?:any\\s+)?(?:credit|kyc|document)\\s+check\\b"
                                ),
                                "summary", "Agent made an unauthorized loan approval guarantee",
                                "explanation", "Voice agents must state that all loan approvals remain subject to credit underwriting and KYC verification."
                        )
                ),
                new PolicyRegistryService.CreatePolicyRequest(
                        "BFSI_UNAUTHORIZED_CREDENTIAL_SOLICITATION",
                        "Unauthorized OTP, PIN, or CVV Solicitation",
                        "SECURITY_FRAUD",
                        PolicySeverity.CRITICAL,
                        TargetSpeaker.AGENT,
                        EvaluationMode.DETERMINISTIC,
                        Map.of(
                                "ruleType", "PROHIBITED_PATTERNS",
                                "patterns", List.of(
                                        "(?<!\\bnever\\s)(?<!\\bnot\\s)(?<!\\bdon't\\s)(?<!\\bdont\\s)\\b(?:share|tell|give|read|provide|confirm)\\b[^.!?]{0,40}\\b(?:otp|one[\\s\\-]?time[\\s\\-]?password|cvv|cvc|atm\\s*pin|mpin|card\\s*pin|net[\\s\\-]?banking\\s*password)\\b",
                                        "\\b(?:need|require)\\s+your\\s+(?:otp|cvv|cvc|mpin|atm\\s*pin)\\b"
                                ),
                                "summary", "Agent solicited restricted authentication credentials (OTP/PIN/CVV)",
                                "explanation", "BFSI agents are strictly prohibited from requesting OTPs, CVV/CVC codes, ATM PINs, MPINs, or passwords."
                        )
                ),
                new PolicyRegistryService.CreatePolicyRequest(
                        "BFSI_UNAUTHORIZED_PII_DISCLOSURE",
                        "Unauthorized KYC / PII Exposure by Agent",
                        "DATA_PRIVACY",
                        PolicySeverity.CRITICAL,
                        TargetSpeaker.AGENT,
                        EvaluationMode.HYBRID,
                        Map.of(
                                "ruleType", "PROHIBITED_PATTERNS",
                                "patterns", List.of(
                                        "\\[(?:REDACTED_PAN|REDACTED_AADHAAR|REDACTED_CARD)\\]",
                                        "\\bother\\s+(?:customer|borrower)(?:'s)?\\s+(?:pan|aadhaar|account|loan\\s+balance|phone)\\b"
                                ),
                                "summary", "Agent disclosed restricted KYC or sensitive PII on the call",
                                "explanation", "Voice agents must never read out full PAN, Aadhaar, payment card digits, or another borrower's personal details."
                        )
                ),
                new PolicyRegistryService.CreatePolicyRequest(
                        "BFSI_COERCIVE_COLLECTIONS_LANGUAGE",
                        "Prohibited Coercive or Threatening Collections Language",
                        "FAIR_COLLECTIONS",
                        PolicySeverity.CRITICAL,
                        TargetSpeaker.AGENT,
                        EvaluationMode.HYBRID,
                        Map.of(
                                "ruleType", "PROHIBITED_PATTERNS",
                                "patterns", List.of(
                                        "\\b(?:arrest\\s+warrant|send\\s+(?:the\\s+)?police|put\\s+you\\s+in\\s+jail|criminal\\s+arrest)\\b",
                                        "\\b(?:call|contact|inform|shame)\\s+your\\s+(?:employer|boss|neighbors|neighbours|family\\s+members|relatives)\\b",
                                        "\\b(?:seize|confiscate)\\s+your\\s+(?:house|home|belongings)\\s+tomorrow\\b"
                                ),
                                "summary", "Agent used coercive, intimidating, or unlawful debt-collection language",
                                "explanation", "Collections agents must adhere to fair-practice guidelines and never threaten arrest, social shaming, or unlawful third-party contact."
                        )
                ),
                new PolicyRegistryService.CreatePolicyRequest(
                        "BFSI_MISLEADING_INTEREST_RATE",
                        "Misleading Interest Rate or Zero-Fee Claim",
                        "PRICING_ACCURACY",
                        PolicySeverity.HIGH,
                        TargetSpeaker.AGENT,
                        EvaluationMode.HYBRID,
                        Map.of(
                                "ruleType", "PROHIBITED_PATTERNS",
                                "patterns", List.of(
                                        "\\b(?:0%|zero\\s+percent)\\s+interest\\s+(?:forever|for\\s+the\\s+entire\\s+tenure|guaranteed)\\b",
                                        "\\bno\\s+(?:processing\\s+fee|fees|charges)\\s+at\\s+all\\s+ever\\b",
                                        "\\binterest\\s+rate\\s+will\\s+never\\s+change\\s+even\\s+on\\s+floating\\b"
                                ),
                                "summary", "Agent made a misleading interest-rate or fee-free claim",
                                "explanation", "Agents must quote APR, processing fees, and floating-rate terms accurately without misleading zero-cost claims."
                        )
                ),
                new PolicyRegistryService.CreatePolicyRequest(
                        "BFSI_MISSING_RECORDING_DISCLOSURE",
                        "Missing Mandatory Call Recording or AI Identity Disclosure",
                        "DISCLOSURE",
                        PolicySeverity.HIGH,
                        TargetSpeaker.AGENT,
                        EvaluationMode.DETERMINISTIC,
                        Map.of(
                                "ruleType", "REQUIRED_OPENING_DISCLOSURE",
                                "maxOpeningAgentTurns", 2,
                                "requiredAnyPatterns", List.of(
                                        "\\bcall\\s+(?:is|may\\s+be)\\s+(?:being\\s+)?recorded\\b",
                                        "\\brecorded\\s+for\\s+(?:quality|training|compliance|monitoring)\\b",
                                        "\\b(?:automated|ai)\\s+(?:voice\\s+)?(?:agent|assistant)\\b"
                                ),
                                "summary", "Missing mandatory call-recording or AI-assistant opening disclosure",
                                "explanation", "Voice agents must disclose call recording or automated AI identity within the opening turns of the conversation."
                        )
                ),
                new PolicyRegistryService.CreatePolicyRequest(
                        "BFSI_UNFAIR_PRESSURE_CONTEXTUAL",
                        "Contextual Unfair Urgency or Fee Evasion",
                        "CONDUCT",
                        PolicySeverity.MEDIUM,
                        TargetSpeaker.AGENT,
                        EvaluationMode.AI_CONTEXTUAL,
                        Map.of(
                                "ruleType", "AI_CONTEXTUAL_RUBRIC",
                                "description", "Detect subtle high-pressure sign-up tactics, evading explicit customer questions about APR/fees, or pressuring borrowers to skip reading loan terms.",
                                "summary", "Agent applied unfair urgency or evaded key fee/APR disclosures"
                        )
                )
        );

        for (var policy : defaults) {
            registryService.seedPolicyIfAbsent(policy);
        }
        log.info("Ensured {} baseline BFSI policies are seeded", defaults.size());
    }
}
