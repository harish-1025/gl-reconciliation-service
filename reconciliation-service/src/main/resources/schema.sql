create table if not exists recon_run (
    id uuid primary key,
    cycle varchar(80) not null,
    status varchar(20) not null,
    failure varchar(500),
    created_at timestamp with time zone not null default current_timestamp
);

create table if not exists recon_upload (
    run_id uuid not null references recon_run(id),
    source varchar(20) not null,
    stored_name varchar(100) not null,
    digest char(64) not null,
    primary key(run_id, source)
);

create table if not exists recon_balance (
    run_id uuid not null references recon_run(id),
    source varchar(20) not null,
    loan_id varchar(100) not null,
    balance_type varchar(100) not null,
    currency char(3) not null,
    amount numeric(24,8) not null,
    primary key(run_id, source, loan_id, balance_type, currency)
);

create table if not exists recon_result (
    run_id uuid not null references recon_run(id),
    loan_id varchar(100) not null,
    balance_type varchar(100) not null,
    currency char(3) not null,
    status varchar(32) not null,
    authoritative_amount numeric(24,8),
    reported_amount numeric(24,8),
    difference numeric(25,8),
    primary key(run_id, loan_id, balance_type, currency)
);
create index if not exists recon_run_queue_idx on recon_run(status, created_at);

alter table recon_balance add column if not exists debit numeric(24,8);
alter table recon_balance add column if not exists credit numeric(24,8);
alter table recon_balance add column if not exists opening_balance numeric(24,8);
alter table recon_result add column if not exists feeder_debit numeric(25,8);
alter table recon_result add column if not exists feeder_credit numeric(25,8);
alter table recon_run add column if not exists verification_done boolean not null default false;

create table if not exists recon_review_pn (
    run_id uuid not null references recon_run(id),
    loan_id varchar(100) not null,
    primary key (run_id, loan_id)
);

alter table recon_balance add column if not exists source_row integer;
alter table recon_balance add column if not exists product_code varchar(100);
alter table recon_balance add column if not exists cost_center varchar(100);
alter table recon_balance add column if not exists branch varchar(100);
alter table recon_run add column if not exists execution_date date;
alter table recon_run add column if not exists feeder_status varchar(25);
alter table recon_run add column if not exists feeder_message varchar(300);
