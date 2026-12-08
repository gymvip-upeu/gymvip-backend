package com.gymvip.exception;
import com.gymvip.model.ScheduleIssue;
public class ScheduleConflictException extends ConflictException {
    private final ScheduleIssue issue;
    public ScheduleConflictException(ScheduleIssue issue){super(issue.message());this.issue=issue;}
    public String code(){return "SCHEDULE_"+issue.name();}
}
