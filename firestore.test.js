const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

function sampleDoc(uid, localId = "doc_abc_123", overrides = {}) {
  const past = new Date(Date.now() - 5000);
  return {
    userId: uid,
    localDocumentId: localId,
    contentType: "SKY_PHOTO",
    documentType: "OTHER",
    title: "Cloudy Evening Sky",
    mainSubject: "Sunset sky with clouds",
    description: "A photograph showing the sun setting beneath scattered clouds across the open horizon.",
    category: "Photography",
    keywords: ["sunset", "evening sky", "clouds", "horizon", "sunlight"],
    processingStatus: "COMPLETED",
    detectedLanguage: "UNKNOWN",
    aiProvider: "GEMINI_CLOUD_MULTIMODAL",
    modelVersion: "gemini-4-hydrogen",
    createdAt: past,
    updatedAt: past,
    ...overrides,
  };
}

test("Unauthenticated user: denied across documents, visual analysis, logs, and dataset", async () => {
  const unauth = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauth.collection(`users/${ALICE_UID}/documents`).get());
  await assertFails(unauth.doc(`users/${ALICE_UID}/documents/doc_1`).set(sampleDoc(ALICE_UID)));
  await assertFails(unauth.collection(`users/${ALICE_UID}/dataset_examples`).get());
  await assertFails(unauth.collection(`users/${ALICE_UID}/ai_processing_logs`).get());
});

test("Cross-user isolation: Bob cannot read, write, or delete Alice's records", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().doc(`users/${ALICE_UID}/documents/doc_1`).set(sampleDoc(ALICE_UID));
  });
  const bob = testEnv.authenticatedContext(BOB_UID).firestore();
  await assertFails(bob.doc(`users/${ALICE_UID}/documents/doc_1`).get());
  await assertFails(bob.collection(`users/${ALICE_UID}/documents`).get());
  await assertFails(bob.doc(`users/${ALICE_UID}/documents/doc_1`).delete());
  await assertFails(bob.doc(`users/${ALICE_UID}/documents/doc_2`).set(sampleDoc(ALICE_UID)));
});

test("Owner: creates, lists, updates, and deletes multimodal document record", async () => {
  const alice = testEnv.authenticatedContext(ALICE_UID).firestore();
  await assertSucceeds(alice.doc(`users/${ALICE_UID}/documents/doc_1`).set(sampleDoc(ALICE_UID)));
  await assertSucceeds(alice.collection(`users/${ALICE_UID}/documents`).get());

  // Valid partial update preserving createdAt & localDocumentId
  await assertSucceeds(
    alice.doc(`users/${ALICE_UID}/documents/doc_1`).update({
      title: "Golden Sunset Over Horizon",
      keywords: ["sunset", "horizon", "clouds", "golden hour"],
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Reject ghost field ("shadow update")
  await assertFails(
    alice.doc(`users/${ALICE_UID}/documents/doc_1`).update({
      isAdmin: true,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Reject extra @DocumentId field on create
  await assertFails(
    alice.doc(`users/${ALICE_UID}/documents/doc_extra`).set(sampleDoc(ALICE_UID, "doc_extra", { id: "doc_extra" }))
  );

  // Reject future timestamp
  await assertFails(
    alice.doc(`users/${ALICE_UID}/documents/doc_future`).set(
      sampleDoc(ALICE_UID, "doc_future", { createdAt: new Date(Date.now() + 60000) })
    )
  );

  // Reject immutable createdAt modification
  await assertFails(
    alice.doc(`users/${ALICE_UID}/documents/doc_1`).update({
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );

  await assertSucceeds(alice.doc(`users/${ALICE_UID}/documents/doc_1`).delete());
});

test("Owner: visual_analysis and metadata_fields subcollections enforce bounds", async () => {
  const alice = testEnv.authenticatedContext(ALICE_UID).firestore();
  const past = new Date(Date.now() - 5000);
  await assertSucceeds(
    alice.doc(`users/${ALICE_UID}/documents/doc_1/visual_analysis/page_1`).set({
      userId: ALICE_UID,
      localDocumentId: "doc_1",
      pageNumber: 1,
      mainSubject: "Analog wall clock",
      visualDescription: "White circular wall clock mounted on a light wall with hands readable at 10:30.",
      detectedObjects: ["wall clock", "clock hands", "numerals"],
      sceneType: "indoor",
      confidence: 0.91,
      modelVersion: "gemini-4-hydrogen",
      createdAt: past,
    })
  );
  await assertSucceeds(
    alice.collection(`users/${ALICE_UID}/documents/doc_1/visual_analysis`).get()
  );
  // Reject invalid confidence > 1
  await assertFails(
    alice.doc(`users/${ALICE_UID}/documents/doc_1/visual_analysis/page_2`).set({
      userId: ALICE_UID,
      localDocumentId: "doc_1",
      pageNumber: 2,
      mainSubject: "Bad confidence",
      visualDescription: "desc",
      detectedObjects: [],
      confidence: 1.5,
      modelVersion: "gemini-4-hydrogen",
      createdAt: past,
    })
  );
  await assertSucceeds(
    alice.doc(`users/${ALICE_UID}/documents/doc_1/metadata_fields/total_amount`).set({
      userId: ALICE_UID,
      localDocumentId: "doc_1",
      fieldName: "total_amount",
      fieldLabel: "Total amount",
      fieldValue: "₹45,000",
      sourcePage: 1,
      confidence: 0.95,
      verificationStatus: "USER_VERIFIED",
      updatedAt: past,
    })
  );
});

test("Owner: ai_processing_logs are append-only (no update) and deletable", async () => {
  const alice = testEnv.authenticatedContext(ALICE_UID).firestore();
  const past = new Date(Date.now() - 2000);
  await assertSucceeds(
    alice.doc(`users/${ALICE_UID}/ai_processing_logs/log_1`).set({
      userId: ALICE_UID,
      localDocumentId: "doc_1",
      provider: "GEMINI_CLOUD_MULTIMODAL",
      model: "gemini-4-hydrogen",
      processingStatus: "COMPLETED",
      processingDurationMs: 1420,
      createdAt: past,
    })
  );
  await assertFails(
    alice.doc(`users/${ALICE_UID}/ai_processing_logs/log_1`).update({
      processingStatus: "FAILED",
    })
  );
  await assertSucceeds(alice.doc(`users/${ALICE_UID}/ai_processing_logs/log_1`).delete());
});

test("Owner: dataset_examples require explicit consent on create and support withdrawal/deletion", async () => {
  const alice = testEnv.authenticatedContext(ALICE_UID).firestore();
  const past = new Date(Date.now() - 3000);

  // Reject unconsented creation
  await assertFails(
    alice.doc(`users/${ALICE_UID}/dataset_examples/ex_unconsented`).set({
      userId: ALICE_UID,
      sourceDocumentId: "doc_1",
      inputType: "SKY_PHOTO",
      aiGeneratedDescription: "Sunset clouds",
      aiGeneratedKeywords: ["sunset", "clouds"],
      contentCategory: "Photography",
      documentType: "OTHER",
      consentForModelDevelopment: false,
      reviewStatus: "PENDING",
      modelVersion: "gemini-4-hydrogen",
      createdAt: past,
      updatedAt: past,
    })
  );

  // Accept explicitly consented example
  await assertSucceeds(
    alice.doc(`users/${ALICE_UID}/dataset_examples/ex_1`).set({
      userId: ALICE_UID,
      sourceDocumentId: "doc_1",
      inputType: "SKY_PHOTO",
      aiGeneratedDescription: "Sunset clouds",
      userCorrectedDescription: "Orange evening sky with scattered clouds above the horizon",
      aiGeneratedKeywords: ["sunset", "clouds"],
      userCorrectedKeywords: ["sunset", "evening sky", "clouds", "horizon"],
      contentCategory: "Photography",
      documentType: "OTHER",
      consentForModelDevelopment: true,
      reviewStatus: "APPROVED",
      modelVersion: "gemini-4-hydrogen",
      createdAt: past,
      updatedAt: past,
    })
  );

  // Withdraw consent
  await assertSucceeds(
    alice.doc(`users/${ALICE_UID}/dataset_examples/ex_1`).update({
      consentForModelDevelopment: false,
      reviewStatus: "REJECTED",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Delete example
  await assertSucceeds(alice.doc(`users/${ALICE_UID}/dataset_examples/ex_1`).delete());
});
