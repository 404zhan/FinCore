-- Run only on the dedicated benchmark database.
with sums as (select account,sum(delta) total from entries group by account),
pairs as (select payment,count(*) n,sum(delta) net from entries group by payment)
select json_build_object(
 'payments',(select count(*) from payments),
 'entries',(select count(*) from entries),
 'unbalanced',(select count(*) from payments p left join pairs on p.id=pairs.payment where n is distinct from 2 or net<>0),
 'balance_mismatches',(select count(*) from accounts a left join sums on a.id=sums.account where balance<>coalesce(total,0)),
 'net_paise',(select sum(balance) from accounts),
 'duplicate_keys',(select count(*) from (select actor,request_key from payments group by 1,2 having count(*)>1) d),
 'pending_events',(select count(*) from outbox where sent is null),
 'notices',(select count(*) from notices),
 'fsync',current_setting('fsync'),'synchronous_commit',current_setting('synchronous_commit'));
