SELECT jsonb_build_object(
    'documents', (SELECT jsonb_agg(to_jsonb(d) ORDER BY id) FROM candidate_document d),
    'document_revisions', (SELECT jsonb_agg(to_jsonb(d) ORDER BY id) FROM candidate_document_revision d),
    'sources', (SELECT jsonb_agg(to_jsonb(s) ORDER BY relative_ref) FROM candidate_document_source s),
    'draft', (SELECT to_jsonb(d) FROM candidate_draft d),
    'draft_documents', (SELECT jsonb_agg(to_jsonb(d) ORDER BY revision_id) FROM candidate_draft_document d),
    'approved', (SELECT jsonb_agg(to_jsonb(a) ORDER BY version) FROM candidate_approved a),
    'approved_documents', (SELECT jsonb_agg(to_jsonb(d) ORDER BY version, revision_id) FROM candidate_approved_document d),
    'active', (SELECT to_jsonb(a) FROM active_candidate_profile a)
);
