const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_pharmacist_1";
const BOB_UID = "bob_pharmacist_2";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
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

function buildPrescriptionPayload(userId, nowPast) {
  return {
    userId,
    localId: "rx_local_1001",
    title: "Prescription - 2026-12-04",
    sourceType: "CAMERA",
    pageCount: 1,
    languageDetected: "mixed",
    clinicalNotes: "Handwritten Rx scan",
    blurDetected: false,
    verificationStatus: "NEEDS_PHARMACIST_REVIEW",
    analysisProvider: "gemini-4-hydrogen",
    medications: [
      {
        originalHandwrittenText: "Amoxil 500mg cap",
        mostLikelyInterpretation: "Amoxicillin 500mg Capsule",
        genericName: "Amoxicillin",
        strength: "500 mg",
        dosageForm: "Capsule",
        confidenceScore: 0.92,
      },
    ],
    syncVersion: 1,
    clientUpdatedAtMillis: nowPast.getTime(),
    confirmationAuditHistory: [],
    createdAt: nowPast,
    updatedAt: nowPast,
  };
}

function buildSavedMedicinePayload(userId, nowPast) {
  return {
    userId,
    drugKey: "amoxicillin",
    genericName: "Amoxicillin",
    genericNameAr: "أموكسيسيلين",
    brandNames: ["Amoxil", "Ospamox"],
    activeIngredient: "Amoxicillin trihydrate",
    pharmaceuticalClass: "Aminopenicillin",
    therapeuticClass: "Antibacterial",
    strengths: ["250 mg", "500 mg"],
    dosageForms: ["Capsule", "Oral Suspension"],
    manufacturers: ["GlaxoSmithKline", "Shaphaco"],
    countryOfManufacture: "UK / Yemen",
    indications: "Bacterial infections of respiratory tract, ENT, UTI.",
    contraindications: "Penicillin hypersensitivity.",
    adverseEffects: "Nausea, diarrhea, rash.",
    drugInteractions: "Warfarin, Methotrexate, Allopurinol.",
    precautions: "Adjust in severe renal impairment.",
    storageInfo: "Store below 25°C in a dry place.",
    sourceLinks: ["https://api.fda.gov/drug/label.json"],
    verifiedDate: "2026-12-04",
    yemenCatalog: true,
    createdAt: nowPast,
    updatedAt: nowPast,
  };
}

test("Unauthenticated users are denied across all collections", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const past = new Date(Date.now() - 2000);

  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("prescriptions").get()
  );
  await assertFails(
    unauthDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("prescriptions")
      .doc("rx_1")
      .set(buildPrescriptionPayload(ALICE_UID, past))
  );
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("saved_medicines").get()
  );
});

test("Cross-user access is strictly blocked", async () => {
  const past = new Date(Date.now() - 5000);
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx
      .firestore()
      .collection("users")
      .doc(BOB_UID)
      .collection("prescriptions")
      .doc("rx_bob")
      .set(buildPrescriptionPayload(BOB_UID, past));
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  await assertFails(
    aliceDb.collection("users").doc(BOB_UID).collection("prescriptions").doc("rx_bob").get()
  );
  await assertFails(
    aliceDb.collection("users").doc(BOB_UID).collection("prescriptions").get()
  );
  await assertFails(
    aliceDb
      .collection("users")
      .doc(BOB_UID)
      .collection("prescriptions")
      .doc("rx_bob")
      .update({ title: "Tampered", updatedAt: new Date(Date.now() - 1000) })
  );
  await assertFails(
    aliceDb
      .collection("users")
      .doc(BOB_UID)
      .collection("prescriptions")
      .doc("rx_bob")
      .delete()
  );
});

test("Owner can create, update, list, and delete valid profile and prescriptions", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const past = new Date(Date.now() - 5000);

  // Profile create & partial update
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("profile")
      .doc("settings")
      .set({
        userId: ALICE_UID,
        preferredLanguage: "ar",
        cloudConsent: true,
        retentionDays: 30,
        createdAt: past,
        updatedAt: past,
      })
  );
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("profile")
      .doc("settings")
      .update({
        preferredLanguage: "en",
        updatedAt: new Date(Date.now() - 1000),
      })
  );

  // Prescription create, list, confirm, confirmed edit, monotonicity/history checks, and delete
  const rxRef = aliceDb
    .collection("users")
    .doc(ALICE_UID)
    .collection("prescriptions")
    .doc("rx_alice_1");

  await assertSucceeds(rxRef.set(buildPrescriptionPayload(ALICE_UID, past)));
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("prescriptions").get()
  );

  const firstAuditEntry = {
    timestampMillis: Date.now() - 1000,
    actorUid: ALICE_UID,
    action: "CONFIRMED",
    medicationId: "med_1",
    previousStatus: "UNCERTAIN_NEEDS_REVIEW",
    newStatus: "PHARMACIST_CONFIRMED",
  };

  await assertSucceeds(
    rxRef.update({
      verificationStatus: "PHARMACIST_CONFIRMED",
      clinicalNotes: "Verified by Dr. Abdulmajeed",
      syncVersion: 2,
      clientUpdatedAtMillis: Date.now() - 1000,
      confirmationAuditHistory: [firstAuditEntry],
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Editing an already PHARMACIST_CONFIRMED prescription updates medications, title, notes, version & audit log
  const editAuditEntry = {
    timestampMillis: Date.now() - 800,
    actorUid: ALICE_UID,
    action: "EDITED_CONFIRMED",
    medicationId: "med_1",
    previousGenericName: "Amoxicillin",
    newGenericName: "Amoxicillin / Clavulanic Acid",
    previousStrength: "500 mg",
    newStrength: "1000 mg",
    previousDosageForm: "Capsule",
    newDosageForm: "Tablet",
    previousStatus: "PHARMACIST_CONFIRMED",
    newStatus: "PHARMACIST_CONFIRMED",
  };
  await assertSucceeds(
    rxRef.update({
      title: "Augmentin 1g Verified",
      clinicalNotes: "Updated strength and dosage form after pharmacist re-check",
      medications: [
        {
          id: "med_1",
          originalHandwrittenText: "Aug 1g tab",
          mostLikelyInterpretation: "Amoxicillin / Clavulanic Acid 1000 mg Tablet",
          genericName: "Amoxicillin / Clavulanic Acid",
          strength: "1000 mg",
          dosageForm: "Tablet",
          confidenceScore: 0.98,
          verificationStatus: "PHARMACIST_CONFIRMED",
        },
      ],
      syncVersion: 3,
      clientUpdatedAtMillis: Date.now() - 800,
      confirmationAuditHistory: [firstAuditEntry, editAuditEntry],
      updatedAt: new Date(Date.now() - 800),
    })
  );

  // Once PHARMACIST_CONFIRMED, status cannot regress to NEEDS_PHARMACIST_REVIEW
  await assertFails(
    rxRef.update({
      verificationStatus: "NEEDS_PHARMACIST_REVIEW",
      syncVersion: 4,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Monotonic syncVersion cannot decrease
  await assertFails(
    rxRef.update({
      clinicalNotes: "Stale client overwrite",
      syncVersion: 1,
      updatedAt: new Date(Date.now() - 450),
    })
  );

  // Audit history is append-only and cannot shrink
  await assertFails(
    rxRef.update({
      clinicalNotes: "Attempted audit truncation",
      syncVersion: 4,
      confirmationAuditHistory: [firstAuditEntry],
      updatedAt: new Date(Date.now() - 400),
    })
  );

  // Notes update with non-decreasing syncVersion & audit history succeeds
  await assertSucceeds(
    rxRef.update({
      clinicalNotes: "Dispensed complete course",
      syncVersion: 4,
      clientUpdatedAtMillis: Date.now() - 300,
      updatedAt: new Date(Date.now() - 300),
    })
  );

  await assertSucceeds(rxRef.delete());
});

test("Owner can create, update, list, and delete saved medicines; ghost fields and future timestamps fail", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const past = new Date(Date.now() - 5000);
  const medRef = aliceDb
    .collection("users")
    .doc(ALICE_UID)
    .collection("saved_medicines")
    .doc("amoxicillin");

  await assertSucceeds(medRef.set(buildSavedMedicinePayload(ALICE_UID, past)));
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("saved_medicines").get()
  );

  // Ghost field 'id' rejected
  const withId = buildSavedMedicinePayload(ALICE_UID, past);
  withId.id = "amoxicillin";
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("saved_medicines")
      .doc("amoxicillin_2")
      .set(withId)
  );

  // Future timestamp rejected
  const futurePayload = buildSavedMedicinePayload(ALICE_UID, new Date(Date.now() + 60000));
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("saved_medicines")
      .doc("amoxicillin_future")
      .set(futurePayload)
  );

  // Valid partial update
  await assertSucceeds(
    medRef.update({
      verifiedDate: "2026-12-05",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Immutable createdAt mutation rejected
  await assertFails(
    medRef.update({
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );

  await assertSucceeds(medRef.delete());
});

test("Prescription deletion tombstones enforce ownership, immutability, non-deletion, and anti-resurrection", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const past = new Date(Date.now() - 5000);
  const rxId = "rx_deleted_101";

  const rxRef = aliceDb
    .collection("users")
    .doc(ALICE_UID)
    .collection("prescriptions")
    .doc(rxId);
  const tombRef = aliceDb
    .collection("users")
    .doc(ALICE_UID)
    .collection("prescription_tombstones")
    .doc(rxId);

  // Create and confirm a prescription, then delete it and write its tombstone
  await assertSucceeds(rxRef.set(buildPrescriptionPayload(ALICE_UID, past)));
  await assertSucceeds(
    tombRef.set({
      userId: ALICE_UID,
      prescriptionId: rxId,
      deletedByUid: ALICE_UID,
      deletedAtMillis: past.getTime(),
      syncStatus: "ACKNOWLEDGED",
      createdAt: past,
      updatedAt: past,
    })
  );
  await assertSucceeds(rxRef.delete());

  // Listing and updating own tombstone timestamp monotonically succeeds
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("prescription_tombstones").get()
  );
  await assertSucceeds(
    tombRef.update({
      deletedAtMillis: past.getTime() + 1000,
      syncStatus: "ACKNOWLEDGED",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Recreating a deleted prescription with an existing tombstone fails (anti-resurrection)
  await assertFails(rxRef.set(buildPrescriptionPayload(ALICE_UID, new Date(Date.now() - 500))));

  // Tombstone deletion is forbidden even for owner
  await assertFails(tombRef.delete());

  // Decreasing deletedAtMillis or mutating immutable identity fails
  await assertFails(
    tombRef.update({
      deletedAtMillis: past.getTime() - 100,
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(
    tombRef.update({
      deletedByUid: BOB_UID,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Future timestamp rejected
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("prescription_tombstones")
      .doc("rx_future_tomb")
      .set({
        userId: ALICE_UID,
        prescriptionId: "rx_future_tomb",
        deletedByUid: ALICE_UID,
        deletedAtMillis: Date.now(),
        syncStatus: "ACKNOWLEDGED",
        createdAt: new Date(Date.now() + 60000),
        updatedAt: new Date(Date.now() + 60000),
      })
  );

  // Cross-user read/write on tombstones is blocked
  await assertFails(
    bobDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("prescription_tombstones")
      .doc(rxId)
      .get()
  );
  await assertFails(
    bobDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("prescription_tombstones")
      .doc("rx_forged")
      .set({
        userId: ALICE_UID,
        prescriptionId: "rx_forged",
        deletedByUid: BOB_UID,
        deletedAtMillis: past.getTime(),
        syncStatus: "ACKNOWLEDGED",
        createdAt: past,
        updatedAt: past,
      })
  );
});

