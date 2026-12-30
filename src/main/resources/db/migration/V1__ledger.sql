create table customers (
 id uuid primary key default gen_random_uuid(),
 email text unique not null,
 password_hash text not null,
 role text not null default 'CUSTOMER' check (role in ('CUSTOMER','ADMIN'))
);
create table sessions (
 token_hash text primary key,
 customer uuid not null references customers,
 expires timestamptz not null default now() + interval '7 days'
);
create table accounts (
 id uuid primary key default gen_random_uuid(),
 owner uuid references customers,
 label text not null,
 state text not null default 'OPEN' check(state in ('OPEN','FROZEN','CLOSED')),
 balance bigint not null default 0 check(owner is null or balance >= 0),
 created timestamptz not null default clock_timestamp(),
 check((owner is null) = (id = '00000000-0000-0000-0000-000000000000'))
);
insert into accounts(id,label) values ('00000000-0000-0000-0000-000000000000','Simulation clearing account');
create index owner_accounts on accounts(owner);
create table payments (
 id uuid primary key default gen_random_uuid(),
 actor uuid not null references customers,
 request_key uuid not null,
 kind text not null check(kind in ('DEPOSIT','WITHDRAWAL','TRANSFER','REVERSAL')),
 source uuid not null references accounts,
 destination uuid not null references accounts,
 amount bigint not null check(amount between 1 and 100000000),
 original uuid unique references payments,
 created timestamptz not null default clock_timestamp(),
 unique(actor,request_key),
 check(source <> destination),
 check((kind='REVERSAL')=(original is not null))
);
create index outgoing on payments(source,created desc,id desc);
create index incoming on payments(destination,created desc,id desc);
-- Independent signed entries for every posting. The application never updates them.
create table entries (
 payment uuid not null references payments,
 account uuid not null references accounts,
 delta bigint not null check (delta <> 0),
 primary key(payment,account)
);
create index by_account on entries(account);
create function immutable_record() returns trigger language plpgsql as $$
begin raise exception 'Journal records are immutable'; end $$;
create trigger keep_entries before update or delete on entries for each row execute function immutable_record();
create trigger keep_payments before update or delete on payments for each row execute function immutable_record();
create function balanced() returns trigger language plpgsql as $$
begin
 if (select count(*) from entries where payment=NEW.id) <> 2
 or not exists (select 1 from entries where payment=NEW.id and account=NEW.source and delta=-NEW.amount)
 or not exists (select 1 from entries where payment=NEW.id and account=NEW.destination and delta=NEW.amount)
 then raise exception 'Invalid journal pair'; end if;
 return null;
end $$;
create constraint trigger check_pair after insert on payments deferrable initially deferred
 for each row execute function balanced();
create function check_entry() returns trigger language plpgsql as $$
begin
 if not exists (select 1 from payments where id=NEW.payment and
 ((source=NEW.account and -amount=NEW.delta) or (destination=NEW.account and amount=NEW.delta)))
 then raise exception 'Entry does not match payment'; end if;
 return NEW;
end $$;
create trigger match_entry before insert on entries for each row execute function check_entry();
create table audit (
 id bigint generated always as identity primary key,
 actor uuid not null references customers, action text not null, subject uuid not null,
 created timestamptz not null default clock_timestamp()
);
create trigger keep_audit before update or delete on audit for each row execute function immutable_record();
create table outbox (
 payment uuid primary key references payments, sent timestamptz, attempts int not null default 0,
 due timestamptz not null default clock_timestamp()
);
create index pending on outbox(due) where sent is null;
create table notices (
 customer uuid references customers, payment uuid references payments,
 created timestamptz not null default clock_timestamp(), primary key(customer,payment)
);
create index inbox on notices(customer,created desc);
