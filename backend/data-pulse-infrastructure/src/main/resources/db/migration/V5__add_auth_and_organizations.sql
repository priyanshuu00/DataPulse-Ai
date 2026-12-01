CREATE TABLE organizations (
    id UUID PRIMARY KEY,
    name VARCHAR(255) NOT NULL,
    invite_code VARCHAR(20) NOT NULL UNIQUE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE users (
    id UUID PRIMARY KEY,
    name VARCHAR(255) NOT NULL,
    email VARCHAR(255) UNIQUE,
    phone VARCHAR(40) UNIQUE,
    password_hash VARCHAR(255),
    auth_provider VARCHAR(20) NOT NULL,
    role VARCHAR(30) NOT NULL,
    organization_id UUID REFERENCES organizations(id),
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE otp_codes (
    id UUID PRIMARY KEY,
    phone VARCHAR(40) NOT NULL,
    code_hash VARCHAR(255) NOT NULL,
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
    used BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- Nullable so existing demo datasets keep working; they stay invisible until assigned an owner.
ALTER TABLE datasets ADD COLUMN owner_id UUID;
ALTER TABLE datasets ADD COLUMN organization_id UUID;

CREATE INDEX idx_datasets_owner_id ON datasets(owner_id);
CREATE INDEX idx_datasets_organization_id ON datasets(organization_id);
CREATE INDEX idx_users_email ON users(email);
CREATE INDEX idx_users_phone ON users(phone);
CREATE INDEX idx_otp_codes_phone ON otp_codes(phone);
