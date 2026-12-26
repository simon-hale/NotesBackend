-- Read-only. All four result sets must be empty. MySQL 8.0.13+.
SELECT u.id FROM `user` u LEFT JOIN directory d ON d.user_id=u.id AND d.parent_id IS NULL
 GROUP BY u.id HAVING COUNT(d.id)<>1;
WITH RECURSIVE tree AS (
 SELECT id,user_id,CAST(CONCAT(id,'/') AS CHAR(1024)) AS p FROM directory WHERE parent_id IS NULL
 UNION ALL
 SELECT d.id,d.user_id,CONCAT(t.p,d.id,'/') FROM tree t JOIN directory d
 ON d.parent_id=t.id AND d.user_id=t.user_id WHERE CHAR_LENGTH(t.p)<=1000
)
SELECT d.id AS directory_id,f.id AS file_id FROM directory d LEFT JOIN tree t
 ON t.id=d.id AND t.user_id=d.user_id LEFT JOIN `file` f ON f.parent_id=d.id
 WHERE t.id IS NULL OR CHAR_LENGTH(t.p)>1000 OR
 (f.id IS NOT NULL AND (f.user_id<>d.user_id OR NOT (BINARY f.string_of_path <=> BINARY t.p)));
SELECT f.id FROM `file` f LEFT JOIN directory d ON d.id=f.parent_id AND d.user_id=f.user_id
 WHERE d.id IS NULL OR f.string_of_path IS NULL OR f.name IN ('','.','..')
 OR f.name LIKE '%/%' OR INSTR(f.name,CHAR(92))>0 OR f.name REGEXP '[[:cntrl:]]'
 OR OCTET_LENGTH(CONCAT('user/',f.user_id,'/',f.string_of_path,f.name))>1023;
SELECT MIN(id),COUNT(*) FROM `file`
 GROUP BY BINARY CONCAT('user/',user_id,'/',string_of_path,name) HAVING COUNT(*)>1;
