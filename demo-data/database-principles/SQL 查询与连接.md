# SQL 查询与连接

## 内连接与左连接

INNER JOIN 只保留两张表满足连接条件的组合。LEFT JOIN 还保留左表未匹配的行，右侧列填 NULL。要列出所有学生及其成绩，包括没有选课的学生，应以学生表为左表，对选课表做左连接。

## WHERE 和 HAVING 的区别

WHERE 在分组前筛选行，HAVING 在分组后筛选组。例如查询及格人数至少 10 人的课程，可以先用 WHERE score >= 60，再 GROUP BY course_id，最后 HAVING COUNT(*) >= 10。

## 聚合函数与空值

COUNT(*) 统计所有行，COUNT(score) 只统计 score 非空的行。AVG(score) 也会忽略空值。若三条成绩为 80、100、NULL，前两个计数分别为 3 和 2，平均成绩为 90。是否把缺考记成零分，应由业务规则明确决定。
