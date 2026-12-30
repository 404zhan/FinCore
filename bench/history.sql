-- Compare identical copies of the measured dataset in this session only.
create temporary table plain as select * from payments;
create temporary table tuned as select * from payments;
create index on tuned(source,created desc,id desc);
create index on tuned(destination,created desc,id desc);
analyze plain;
analyze tuned;
create temporary table samples (version text,ms numeric);
do $$
declare
 subject uuid;
 rel text;
 result json;
begin
 for i in 1..120 loop
 select id into subject from accounts where owner is not null order by created offset ((i-1)%24) limit 1;
 foreach rel in array (case when i%2=0 then array['plain','tuned'] else array['tuned','plain'] end) loop
 execute format('explain (analyze,timing off,format json)
 (select * from %I where source=$1 order by created desc,id desc limit 50)
 union all
 (select * from %I where destination=$1 order by created desc,id desc limit 50)
 order by created desc,id desc limit 50',rel,rel) into result using subject;
 if i>24 then insert into samples values(rel,(result->0->>'Execution Time')::numeric); end if;
 end loop;
 end loop;
end $$;
select version,count(*) as samples,percentile_cont(0.5) within group(order by ms) median_ms,
percentile_cont(0.95) within group(order by ms) p95_ms from samples group by version order by version;
