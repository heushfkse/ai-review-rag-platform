package com.aireview.review;

import com.aireview.common.BizException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TaskStateMachineTest {

    @Test
    @DisplayName("合法流转")
    void legalTransitions() {
        assertTrue(TaskStateMachine.canTransit(ReviewState.PENDING, ReviewState.RUNNING));
        assertTrue(TaskStateMachine.canTransit(ReviewState.PENDING, ReviewState.FAILED));
        assertTrue(TaskStateMachine.canTransit(ReviewState.PENDING, ReviewState.CANCELLED));
        assertTrue(TaskStateMachine.canTransit(ReviewState.RUNNING, ReviewState.SUCCESS));
        assertTrue(TaskStateMachine.canTransit(ReviewState.RUNNING, ReviewState.TIMEOUT));
        assertTrue(TaskStateMachine.canTransit(ReviewState.RUNNING, ReviewState.CANCELLED));
        assertDoesNotThrow(() -> TaskStateMachine.assertTransition(ReviewState.RUNNING, ReviewState.SUCCESS));
    }

    @Test
    @DisplayName("非法流转抛异常")
    void illegalTransitions() {
        assertFalse(TaskStateMachine.canTransit(ReviewState.SUCCESS, ReviewState.RUNNING));
        assertFalse(TaskStateMachine.canTransit(ReviewState.FAILED, ReviewState.SUCCESS));
        assertFalse(TaskStateMachine.canTransit(ReviewState.PENDING, ReviewState.SUCCESS));
        assertFalse(TaskStateMachine.canTransit(ReviewState.TIMEOUT, ReviewState.CANCELLED));
        assertThrows(BizException.class,
                () -> TaskStateMachine.assertTransition(ReviewState.SUCCESS, ReviewState.RUNNING));
        assertThrows(BizException.class,
                () -> TaskStateMachine.assertTransition(ReviewState.PENDING, ReviewState.SUCCESS));
    }

    @Test
    @DisplayName("终态不可再流转")
    void terminalStates() {
        for (ReviewState state : ReviewState.values()) {
            if (state.terminal()) {
                for (ReviewState target : ReviewState.values()) {
                    assertFalse(TaskStateMachine.canTransit(state, target), state + " -> " + target + " 应非法");
                }
            }
        }
    }
}
