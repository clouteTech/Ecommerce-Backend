-- Sample state from the approved architecture: SUPER001 (USER001) created ADMIN001 (USER002), scoped to category CAT001.
INSERT INTO admin_profiles (id, admin_code, user_id, full_name, status, created_by_admin_id, version) VALUES
 ('00000000-0000-0000-0006-000000000001','SUPER001','00000000-0000-0000-0000-000000000001','Platform Super Admin','ACTIVE',NULL,0);
INSERT INTO admin_profiles (id, admin_code, user_id, full_name, status, created_by_admin_id, version) VALUES
 ('00000000-0000-0000-0006-000000000002','ADMIN001','00000000-0000-0000-0000-000000000002','Arjun Kumar','ACTIVE','00000000-0000-0000-0006-000000000001',1);

INSERT INTO admin_invitations (id, admin_id, token_hash, status, expires_at, accepted_at) VALUES
 ('00000000-0000-0000-0007-000000000001','00000000-0000-0000-0006-000000000002',
  '1fa9dc25ec0e8e7a5b4a6d3f9a1b2c3d4e5f60718293a4b5c6d7e8f901234567','ACCEPTED', now() + interval '2 days', now());

INSERT INTO admin_status_history (id, admin_id, from_status, to_status, reason, changed_by_admin_id) VALUES
 ('00000000-0000-0000-0008-000000000001','00000000-0000-0000-0006-000000000001',NULL,'ACTIVE','Initial Super Admin','00000000-0000-0000-0006-000000000001'),
 ('00000000-0000-0000-0008-000000000002','00000000-0000-0000-0006-000000000002','PENDING','INVITED','Invitation sent','00000000-0000-0000-0006-000000000001'),
 ('00000000-0000-0000-0008-000000000003','00000000-0000-0000-0006-000000000002','INVITED','ACTIVE','Invitation accepted','00000000-0000-0000-0006-000000000002');

INSERT INTO admin_assignments (id, admin_id, scope_type, scope_value, assigned_by_admin_id) VALUES
 ('00000000-0000-0000-0009-000000000001','00000000-0000-0000-0006-000000000002','CATEGORY','00000000-0000-0000-0005-000000000001','00000000-0000-0000-0006-000000000001');

INSERT INTO admin_operations (id, idempotency_key, operation, admin_id, step, state, retry_count) VALUES
 ('00000000-0000-0000-0010-000000000001','create-admin-0001','CREATE_ADMIN','00000000-0000-0000-0006-000000000002','INVITATION_SENT','COMPLETED',0);