package server;

//import com.sun.javafx.geom.Edge;

import cbaa.Cbaa;
import cbba.Cbba;
import maxsum.Constraint;
import maxsum.Domain;
import maxsum.MaxSum;
import maxsum.Variable;
import server.model.agents.*;
import server.model.Coordinate;
import server.model.MObject;
import server.model.task.PatrolTask;
import server.model.task.Task;
import server.model.task.WaypointTask;
import server.model.task.*;
import maxsum.EvaluationFunction;

import java.util.*;
import java.util.logging.FileHandler;
import java.util.logging.Logger;

/**
 * Object that handles the allocation.
 *  This separates the allocation process form teh backend because it exists to produce a map of agents to taks,
 *  and the rest is handled by the simulator
 * @author Feng Wu, Yuai Liu
 */
/* Edited by Yuai */
/* Edited by Will */

public class Allocator {

    private final static Task TASK_NONE = new WaypointTask("none", null);
    private final static Logger LOGGER = Logger.getLogger(Allocator.class.getName());
    private Map<String, String> oldresult = null; // used in runNoMaxsum() for getting previous result created by maxsum
    private Simulator simulator;
    private List<Map<String, String>> tempAllocationHistory; //History of tempAllocation - used for undo/redo.
    private int tempAllocationHistoryIndex; //Current position in history.

    public Allocator(Simulator simulator) {
        this.simulator = simulator;
        tempAllocationHistory = new ArrayList<>();
        tempAllocationHistory.add(simulator.getState().getAllocation());
    }

    public Map<String, String> getOldResult() {
        return oldresult;
    }

    /**
     * Automatically allocate agents to tasks using the maxsum planning algorithm
     * or random allocation.
     * Result is stored in state's temp allocation.
     * This doesn't actually allocate the agents to the tasks,
     *  a call to Allocator#confirmTempAssignemt will do this.
     */
    public void runAutoAllocation() {
        Map<String, String> allocation = new HashMap<>();
        List<Agent> agentsToAllocate = new ArrayList<>(simulator.getState().getAgents());

        //agentsToAllocate.removeIf(agent -> agent.isManuallyControlled() || agent.isTimedOut() || (agent instanceof AgentHub)
        //        || (agent.getTask() !=null && agent.getTask().getType() == Task.TASK_DEEP_SCAN && ((DeepScanTask) agent.getTask()).hasAgentScanned(agent)));

        List<Agent> newAgentsToAllocate = new ArrayList<>();
        for (Agent agent : agentsToAllocate) {
            if (agent.isManuallyControlled() || agent.isTimedOut() || (agent instanceof AgentHub) || (agent instanceof AgentProgrammed)) {
                // Remove
            } else if (agent.getTask() != null && agent.getTask().getType() == Task.TASK_DEEP_SCAN && ((DeepScanTask) agent.getTask()).hasAgentScanned(agent)) {
                // Remove, but reassign own task
                agent.getTask().addAgent(agent);
                agent.setWorking(true);
            } else {
                // Keep
                newAgentsToAllocate.add(agent);
            }
        }

        agentsToAllocate = newAgentsToAllocate;
        // Last 2 conditions above filter out the case where it is a Deep scan and this agent has done it.
        //  Note that the sequential nature of logical conjunctions protects against exceptions in this instance

        List<Task> tasksToAllocate = new ArrayList<>(simulator.getState().getTasks());

        String allocationStyle = simulator.getState().getAllocationStyle();
        // Remove and ignore deep scans that have been assigned

        //tasksToAllocate.removeIf(task -> task.getType() == Task.TASK_DEEP_SCAN || task.getType() == Task.TASK_GROUND && ((DeepScanTask) task).isBeingWorked());
        // Rescue (ground) tasks are for the ground crews, which pick them up themselves; drones never take them
        tasksToAllocate.removeIf(task -> task.getType() == Task.TASK_GROUND);

        String allocationMethod = simulator.getState().getAllocationMethod();

        if (allocationStyle.equals("bundle")) {
            allocation = computeBundle(allocationMethod, agentsToAllocate, tasksToAllocate, simulator.getState().getEditMode() == 2);
        } else {
            switch (allocationMethod) {
                case "maxsum" -> allocation = compute(agentsToAllocate, tasksToAllocate, simulator.getState().getEditMode() == 2);
                case "maxsumsaturated" -> allocation = computeSaturated(agentsToAllocate, tasksToAllocate);
                case "maxsumwithoverspill" -> allocation = computeWithRandomOverspil(agentsToAllocate, tasksToAllocate, simulator.getState().getEditMode() == 2);
                case "random" -> allocation = randomCompute(agentsToAllocate, tasksToAllocate, simulator.getState().getEditMode() == 2);
                case "bestfirst" -> allocation = bestFirstCompute(agentsToAllocate, tasksToAllocate, simulator.getState().getEditMode() == 2);
            }
        }

        if (allocation != null) {
            simulator.getState().setTempAllocation(allocation);

            //Set temp route of each agent to task coordinate if allocated, else ensure route is empty
            for (Agent agent : simulator.getState().getAgents()) {
                if (allocation.containsKey(agent.getId())) {
                    Task task = simulator.getState().getTask(allocation.get(agent.getId()));
                    if (task.getType() == Task.TASK_PATROL || task.getType() == Task.TASK_REGION) {
                        boolean match = false;
                        for (Coordinate c : ((PatrolTask) task).getPoints()) {
                            if (agent.getTempRoute().contains(c)) {
                                match = true;  // If we already have this route, leave it
                                break;
                            }
                        }
                        if (!match) {
                            agent.setTempRoute(Collections.singletonList(((PatrolTask) task).getNearestPointAbsolute(agent)));
                        }
                        /*
                    } else if (task.getType() == Task.TASK_DEEP_SCAN) {
                        DeepScanTask dst = (DeepScanTask) task;
                        if (dst.hasAgentScanned(agent)) {
                            agent.setTempRoute(Collections.singletonList(simulator.getState().getHubLocation()));
                        } else {
                            agent.setTempRoute(Collections.singletonList(task.getCoordinate()));
                        }

                         */
                if (agent instanceof AgentCommunicating ac) {
                    if (task.getType() == Task.TASK_PATROL || task.getType() == Task.TASK_REGION)
                        ac.setCurrentTask(Collections.singletonList(Coordinate.findCentre(((PatrolTask) task).getPoints())));
                    else
                        ac.setCurrentTask(Collections.singletonList(task.getCoordinate()));
                }
                    } else {
                        agent.setTempRoute(Collections.singletonList(task.getCoordinate()));
                    }
                } else
                    agent.setTempRoute(new ArrayList<>());
            }
            updateAllocationHistory();
        }
    }

    /**
     * Overarching bundle method. Runs the given method specifically, and handles the surrounding assignment
     * This means the algorithm-specific code only needs to produce a
     *  (String to List<String>) HashMap of agent id -> list of task ids,
     *  and the code handles the specifics of assignment in the backend
     * @param allocationMethod
     * @param agentsToAllocate
     * @param tasksToAllocate
     * @param editMode
     * @return
     */
    private Map<String, String> computeBundle(String allocationMethod, List<Agent> agentsToAllocate, List<Task> tasksToAllocate, boolean editMode) {
        HashMap<String, String> result = new HashMap<>();

        //Make sure the assignments won't be modified if the agent is working
        for (Agent agent : agentsToAllocate) {
            if (agent.getTask() != null && agent.isWorking()) {
                if (!tasksToAllocate.contains(agent.getTask()) && agent.getTask().getAgents().size() >= agent.getTask().getGroup()) {
                    agent.setAllocatedTaskId(null);
                    agent.setWorking(false);
                    agent.setSearching(false);
                } else {
                    agent.getTask().addAgent(agent);
                    result.put(agent.getId(), agent.getTask().getId());
                    if (agent.getTask().getAgents().size() >= agent.getTask().getGroup()) {
                        tasksToAllocate.remove(agent.getTask());
                    }

                }
            } else {
                agent.setAllocatedTaskId(null);
                agent.setSearching(false);
                agent.setWorking(false);
            }
        }

        HashMap<String, List<String>> currentAllocation;
        if (allocationMethod.equals("basicbundle")) {
            currentAllocation = basicBundleCompute(agentsToAllocate, tasksToAllocate);
        } else if (allocationMethod.equals("heuristicbundle")) {
            currentAllocation = heuristicBundleCompute(agentsToAllocate, tasksToAllocate);
        } else if (allocationMethod.equals("cbaa")) {
            currentAllocation = cbaaBundleCompute(agentsToAllocate, tasksToAllocate);
        } else if (allocationMethod.equals("cbba")) {
            currentAllocation = cbbaBundleCompute(agentsToAllocate, tasksToAllocate);
        } else if (allocationMethod.equals("cbbacoverage")) {
            currentAllocation = cbbaBundleComputeWithCoverage(agentsToAllocate, tasksToAllocate);
        } else {
            return null;
        }

        currentAllocation.forEach((k, v) -> {
            if (!v.isEmpty()) {
                Iterator<String> taskIt = v.listIterator();
                result.put(k, taskIt.next());
                while (taskIt.hasNext()) {
                    ((AgentVirtual) simulator.getState().getAgent(k)).addTaskToQueue(simulator.getState().getTask(taskIt.next()));
                }
            }
        });

        return result;
    }

    /**
     * Evenly distributes tasks to agents irrespective of distance. Not hugely useful but possibly useful for comparison
     * @param agentsToAllocate
     * @param tasksToAllocate
     * @return
     */
    private HashMap<String, List<String>> basicBundleCompute(List<Agent> agentsToAllocate, List<Task> tasksToAllocate) {
        HashMap<String, List<String>> currentAllocation = new HashMap<>();

        int numTasksPerAgent = Math.floorDiv(tasksToAllocate.size(), agentsToAllocate.size());
        Iterator<Task> taskIt = tasksToAllocate.listIterator();
        agentsToAllocate.forEach(a -> currentAllocation.put(a.getId(), new ArrayList<>()));

        for (Agent a : agentsToAllocate) {
            for (int i = 0; i < numTasksPerAgent; i++) {
                if (taskIt.hasNext()) {
                    currentAllocation.get(a.getId()).add(taskIt.next().getId());
                }
            }
        }

        // Add all remaining tasks one-by-one
        Iterator<Agent> agentIterator = agentsToAllocate.listIterator();
        while (taskIt.hasNext()) {
            currentAllocation.get(agentIterator.next().getId()).add(taskIt.next().getId());
        }
        return currentAllocation;

    }

    /**
     * A basic heuristic approach to bundle based allocation. Uses a bin-packing-esque algorithm
     * @param agentsToAllocate
     * @param tasksToAllocate
     * @return
     */
    private HashMap<String, List<String>> heuristicBundleCompute(List<Agent> agentsToAllocate, List<Task> tasksToAllocate) {
        HashMap<String, List<String>> currentAllocation = new HashMap<>();

        HashMap<String, Double> tasksByWeight = new HashMap<>();
        tasksToAllocate.forEach(t -> tasksByWeight.put(t.getId(), t.getCoordinate().getDistance(simulator.getState().getHubLocation())));
        List<Task> orderedTasks = new ArrayList<>();

        // Bubble sort
        int sz = tasksByWeight.size();
        for (int i=0; i<sz; i++) {
            double highestDist = -1;
            String highestId = null;
            for (var entry : tasksByWeight.entrySet()) {
                if (entry.getValue() > highestDist) {
                    highestDist = entry.getValue();
                    highestId = entry.getKey();
                }
            }
            orderedTasks.add(simulator.getState().getTask(highestId));
            tasksByWeight.remove(highestId);
        }

        // Very simple heuristic that bins into the lowest available bin each time
        agentsToAllocate.forEach(a -> currentAllocation.put(a.getId(), new ArrayList<>()));
        HashMap<String, Double> agentWeights = new HashMap<>();
        agentsToAllocate.forEach(a -> agentWeights.put(a.getId(), 0.0));

        for (Task t : orderedTasks) {
            double weight = t.getCoordinate().getDistance(simulator.getState().getHubLocation());
            double lowestWeight = 999999999;
            String bestBin = null;
            for (var entry : agentWeights.entrySet()) {
                if (entry.getValue() == 0) {
                    bestBin = entry.getKey();
                    break;
                } else if (entry.getValue() < lowestWeight) {
                    lowestWeight = entry.getValue();
                    bestBin = entry.getKey();
                }
            }
            agentWeights.put(bestBin, agentWeights.get(bestBin) + weight);
            currentAllocation.get(bestBin).add(t.getId());
        }

        return currentAllocation;
    }

    /**
     * CBAA algorithm call
     * @param agentsToAllocate
     * @param tasksToAllocate
     * @return
     */
    private HashMap<String, List<String>> cbaaBundleCompute(List<Agent> agentsToAllocate, List<Task> tasksToAllocate) {
        Cbaa cbaa = new Cbaa(agentsToAllocate, tasksToAllocate);
        return cbaa.compute();
    }

    /**
     * CBBA algorithm call
     * @param agentsToAllocate
     * @param tasksToAllocate
     * @return
     */
    private HashMap<String, List<String>> cbbaBundleCompute(List<Agent> agentsToAllocate, List<Task> tasksToAllocate) {
        Cbba cbba = new Cbba(agentsToAllocate, tasksToAllocate, false);
        return cbba.compute();
    }

    /**
     * CBBA algorithm call, with additional step to ensure all agents are assigned to something
     * @param agentsToAllocate
     * @param tasksToAllocate
     * @return
     */
    private HashMap<String, List<String>> cbbaBundleComputeWithCoverage(List<Agent> agentsToAllocate, List<Task> tasksToAllocate) {
        Cbba cbba = new Cbba(agentsToAllocate, tasksToAllocate, true);
        return cbba.compute();
    }

    /**
     * We can use this to manually add an agent->task pair. You must then use confirmAllocation() to enact this
     * @param agentId
     * @param taskId
     */
    public void putInTempAllocation(String agentId, String taskId) {
        putInTempAllocation(agentId, taskId, true);
    }

    /**
     * Put allocation into state's temp allocation.
     * Will remove existing allocation (in temp allocation) of agent if one exists.
     */
    public void putInTempAllocation(String agentId, String taskId, boolean overwrite) {
        //Remove allocation to task if monitor or waypoint task (1 to 1 allocation only!)
        Task task = simulator.getState().getTask(taskId);
        if (task != null) {
            if (overwrite) {
                if (task.getType() == Task.TASK_WAYPOINT || task.getType() == Task.TASK_MONITOR) {
                    simulator.getState().getTempAllocation().entrySet().removeIf(entry -> entry.getValue().equals(taskId));
                }
            }
            //Add new allocation
            simulator.getState().getTempAllocation().put(agentId, taskId);
            //Set agent route to task coordinate.
            Agent agent = simulator.getState().getAgent(agentId);
            if (task.getType() == Task.TASK_PATROL || task.getType() == Task.TASK_REGION)
                agent.setTempRoute(Collections.singletonList(((PatrolTask) task).getNearestPointAbsolute(agent)));
            else
                agent.setTempRoute(Collections.singletonList(task.getCoordinate()));
            updateAllocationHistory();
        } else {
            System.out.println("NULL!");
        }
    }

    /**
     * Move the allocation for the given agent from the main to dropped allocation map.
     * @param agentId - Id of agent.
     */
    public void moveToDroppedAllocation(String agentId) {
        String taskId;
        if((taskId = simulator.getState().getAllocation().get(agentId)) != null) {
            Agent agent = simulator.getState().getAgent(agentId);
            Task task = simulator.getState().getTask(taskId);
            agent.setAllocatedTaskId(null);
            task.removeAgent(agentId);
            simulator.getState().getDroppedAllocation().put(agentId, taskId);
            simulator.getState().getAllocation().remove(agentId);
        }
    }

    /**
     * Remove an allocation from the temporary allocation.
     * @param agentId - Agent to remove allocation for.
     */
    public void removeFromTempAllocation(String agentId) {
        simulator.getState().getTempAllocation().remove(agentId);
        updateAllocationHistory();
    }

    /**
     * Confirms that the given allocation should become the main allocation.
     * Actually allocates agents to tasks based on new (now current) allocation.
     */
    public void confirmAllocation(Map<String, String> allocation) {
        //Copy allocation to main allocation
        Map<String, String> newMainAllocation = new HashMap<>(allocation);
        simulator.getState().setAllocation(newMainAllocation);

        //Clear agents and tasks
        for(Agent agent : simulator.getState().getAgents()) {
            if (!agent.isWorking()) {
                agent.setAllocatedTaskId(null);
                if (simulator.getState().isFlockingEnabled()) {
                    agent.resume();
                }
            }
        }

        for(Task task : simulator.getState().getTasks())
            if (!((task instanceof DeepScanTask) && ((DeepScanTask) task).isBeingWorked())) {
                task.getAgents().clear();
            }

        //Allocate agents to tasks
        for(Map.Entry<String, String> entry : newMainAllocation.entrySet()) {
            Agent agent = simulator.getState().getAgent(entry.getKey());
            Task task = simulator.getState().getTask(entry.getValue());
            if (agent != null && task != null) {
                //Assign
                if(agent.getAllocatedTaskId() == null || !agent.getAllocatedTaskId().equals(task.getId())) {
                    agent.setAllocatedTaskId(task.getId());
                    agent.setWorking(false);
                }
                task.addAgent(agent);

                //Update agent route
                agent.setRoute(agent.getTempRoute());
                if (!(agent instanceof AgentVirtual av && !av.isAlive())) {
                    agent.resume();
                } else {
                    System.out.println("Passing " + agent.getId());
                }

            }
        }

        clearAllocationHistory();
        simulator.getState().getDroppedAllocation().clear();
    }

    /**
     * Take of copy of the real allocation and set the temporary allocation to it.
     */
    public void copyRealAllocToTempAlloc() {
        Map<String, String> newTempAllocation = new HashMap<>(simulator.getState().getAllocation());
        simulator.getState().setTempAllocation(newTempAllocation);
    }

    /**
     * Undo a change to the temporary allocation.
     */
    public void undoAllocationChange() {
        moveAllocationHistory(tempAllocationHistoryIndex-1);
    }

    /**
     * Redo a change to the temporary allocation.
     */
    public void redoAllocationChange() {
        moveAllocationHistory(tempAllocationHistoryIndex+1);
    }

    /**
     * Reset the temporary allocation so it matches the real allocation.
     * Will create a new element in history so the previous temporary allocation can always be accessed.
     */
    public void resetAllocation() {
        copyRealAllocToTempAlloc();
        updateAllocationHistory();
    }

    /**
     * Move the allocation history to a new index.
     * @param newIndex - Index to position the history at. 0 < newIndex < size of history.
     */
    private void moveAllocationHistory(int newIndex) {
        if(newIndex < 0)
            return;
        if(newIndex >= tempAllocationHistory.size())
            return;

        simulator.getState().setTempAllocation(new HashMap<>(tempAllocationHistory.get(newIndex)));
        tempAllocationHistoryIndex = newIndex;
        updateUndoRedoAvailable();
    }

    /**
     * Add a new element to the temporary allocation history at the allocation history index.
     * Will only a new element if the temporary allocation is different from the one at the index.
     */
    private void updateAllocationHistory() {
        if(!simulator.getState().getTempAllocation().equals(tempAllocationHistory.get(tempAllocationHistoryIndex))) {
            //Insert into history
            tempAllocationHistory.add(++tempAllocationHistoryIndex, new HashMap<>(simulator.getState().getTempAllocation()));
            //Remove everything after new insert to maintain continuity.
            tempAllocationHistory.subList(tempAllocationHistoryIndex + 1, tempAllocationHistory.size()).clear();
        }
        updateUndoRedoAvailable();
    }

    /**
     * Clear the allocation history.
     * Will reset the history index to zero.
     */
    public void clearAllocationHistory() {
        tempAllocationHistory.clear();
        tempAllocationHistoryIndex = 0;
        tempAllocationHistory.add(simulator.getState().getAllocation());
        updateUndoRedoAvailable();
    }

    /**
     * Update the undo/redo available states (used to enable/disable the buttons on the client).
     */
    private void updateUndoRedoAvailable() {
        if(tempAllocationHistory.size() > 1) {
            simulator.getState().setAllocationUndoAvailable(tempAllocationHistoryIndex != 0);
            simulator.getState().setAllocationRedoAvailable(tempAllocationHistoryIndex != tempAllocationHistory.size()-1);
        } else {
            simulator.getState().setAllocationUndoAvailable(false);
            simulator.getState().setAllocationRedoAvailable(false);
        }

    }

    //TODO this should be passed a copy of the state at the time of calling
    // Rather than access the state directly in case the state changes during processing
    public void run(Map<Agent, Task> assignment, boolean editMode) {

        List<Agent> agentList = new ArrayList<>(simulator.getState().getAgents());

        //Compute routes
        Map<String, String> result = compute(agentList, new ArrayList<>(simulator.getState().getTasks()), editMode);

        if (result != null) {
            //Assign agents to tasks and vice versa. Also set routes of agents.
            for (String agentId : result.keySet()) {
                String taskId = result.get(agentId);
                Agent agent = simulator.getState().getAgent(agentId);
                Task task = simulator.getState().getTask(taskId);

                if (task != null && agent != null) {
                    task.addAgent(agent);
                    agent.setAllocatedTaskId(task.getId());
                    List<Coordinate> route = new ArrayList<>();
                    route.add(task.getCoordinate());
                    agent.setRoute(route);
                }
            }
        }
    }


    protected Map<String, String> compute(List<Agent> agents, List<Task> tasks, boolean editMode) {
            if (!agents.isEmpty() && !tasks.isEmpty()) {
                Map<String, String> result = runMaxSum(agents, tasks);
                //if (!editMode) oldresult = result;
                oldresult = result;
                return result;
            }
        return null;
    }

    /**
     * Tries to also reassign them to random if they aren't assigned. NOT functional at present
     * @param agents
     * @param tasks
     * @param editMode
     * @return
     */
    protected Map<String, String> computeWithRandomOverspil(List<Agent> agents, List<Task> tasks, boolean editMode) {
        if (!agents.isEmpty() && !tasks.isEmpty()) {
            Map<String, String> result = runMaxSum(agents, tasks);

            // For now hardcode the account for hub
            if (result.size() < agents.size() - 1) {
                List<Agent> spareAgents = new ArrayList<>();
                List<Task> spareTasks = new ArrayList<>();
                for (Agent a : agents) {
                    if (!result.containsKey(a.getId())) {
                        spareAgents.add(a);
                    }
                }
                for (Task t : tasks) {
                    if (!result.containsValue(t.getId())) {
                        spareTasks.add(t);
                    }
                }
                Map<String, String> spareResult = randomCompute(spareAgents, spareTasks, editMode);
                result.putAll(spareResult);
            }

            oldresult = result;
            return result;
        }
        return null;
    }

    /**
     * For each agent, assign the nearest task. Quick and surprisingly effective. Assumes global information as agents
     *  will reassign in the field
     * @param agents
     * @param tasks
     * @param editMode
     * @return
     */
    protected Map<String, String> bestFirstCompute(List<Agent> agents, List<Task> tasks, boolean editMode) {
        if (!agents.isEmpty() && !tasks.isEmpty()) {
            HashMap<String, String> result = new HashMap<>();

            for (Task task : tasks) {
                task.clearAgents();
            }

            List<String> taskIdsToAllocate = new ArrayList<>();

            for (int i=0; i< agents.size(); i++) {
                double minDist = 999999999;
                Task closestTask = null;
                for (Task t : tasks) {
                    double thisDist = simulator.getState().getHubLocation().getDistance(t.getCoordinate());
                    if (thisDist < minDist && !taskIdsToAllocate.contains(t.getId())) {
                        minDist = thisDist;
                        closestTask = t;
                    }
                }
                if (closestTask != null) {
                    taskIdsToAllocate.add(closestTask.getId());
                } else {
                    //System.out.println("passed agent for allocation");
                }
            }

            Iterator<String> tasksIt = taskIdsToAllocate.iterator();
            for (Agent a : agents) {
                if (!(a instanceof Hub) && tasksIt.hasNext()) {
                    result.put(a.getId(), tasksIt.next());
                }
            }

            if (!editMode) oldresult = result;
            return result;
        }
        return null;
    }

    protected Map<String, String> randomCompute(List<Agent> agents, List<Task> tasks, boolean editMode) {
        if (!agents.isEmpty() && !tasks.isEmpty()) {
            HashMap<String, String> result = new HashMap<>();

            for (Task task : tasks) {
                task.clearAgents();
            }

            //Make sure the assignments won't be modified if the agent is working
            ArrayList<Agent> workingAgents = new ArrayList<>();
            for (Agent agent : agents) {
                if (agent.getTask() != null && agent.isWorking()) {
                    if (!tasks.contains(agent.getTask()) && agent.getTask().getAgents().size() >= agent.getTask().getGroup()) {
                        agent.setAllocatedTaskId(null);
                        agent.setWorking(false);
                        agent.setSearching(false);
                    } else {
                        workingAgents.add(agent);
                        agent.getTask().addAgent(agent);
                        result.put(agent.getId(), agent.getTask().getId());
                        if (agent.getTask().getAgents().size() >= agent.getTask().getGroup()) {
                            tasks.remove(agent.getTask());
                        }

                    }
                } else {
                    agent.setAllocatedTaskId(null);
                    agent.setSearching(false);
                    agent.setWorking(false);
                }
            }

            for (Agent agent : workingAgents) {
                agents.remove(agent);
            }
            System.out.println(tasks);
            System.out.println(agents);
            List<Agent> agentsCopy = new ArrayList<>(agents);
            //int i = 0;
            for (Task task : tasks) {
                if (task.getAgents().size() < task.getGroup()) {
                    //if (i < agents.size()) {
                    if (agents.size() > 0) {
                        int rnd = new Random().nextInt(agents.size());
                        Agent agent = agents.get(rnd);
                        result.put(agent.getId(), task.getId());
                        agents.remove(agent);
                    } else {
                        int rnd = new Random().nextInt(agentsCopy.size());
                        Agent agent = agentsCopy.get(rnd);
                        ((AgentVirtual) agent).addTaskToQueue(task);
                    }
                    //i++;
                }
            }

            if (!editMode) oldresult = result;
            return result;
        }
        return null;
    }



    /**
     * "maxsumsaturated": spreads every free agent over the tasks instead of one agent per task.
     * See {@link #runMaxSumSaturated}.
     */
    protected Map<String, String> computeSaturated(List<Agent> agents, List<Task> tasks) {
        if (!agents.isEmpty() && !tasks.isEmpty()) {
            Map<String, String> result = runMaxSumSaturated(agents, tasks);
            oldresult = result;
            return result;
        }
        return null;
    }

    /**
     * Saturated allocation (Will Hunt, Jan 2025, from the dev_RM branch). Each task first gets one agent, then the
     * remaining agents go to the tasks that are furthest below their share, where a task's share is proportional to
     * its length: the route length of a patrol or region, or the distance from the hub for a point task.
     * Pair it with {@code taskGroupSize} in the scenario so that patrol and region tasks accept more than one agent.
     */
    protected Map<String, String> runMaxSumSaturated(List<Agent> agents, List<Task> tasks) {
        Map<String, String> result = new HashMap<>();
        for (Task task : tasks) {
            task.clearAgents();
        }

        // Weight each task by its length, normalised over all tasks
        Map<Task, Double> taskWeights = new HashMap<>();
        double totalPathLength = 0.0;
        for (Task task : tasks) {
            double pathLength;
            if (task instanceof PatrolTask patrolTask) {  // includes RegionTask
                pathLength = patrolTask.getRouteLength();
            } else {
                pathLength = task.getCoordinate().getDistance(simulator.getState().getHubLocation());
            }
            taskWeights.put(task, pathLength);
            totalPathLength += pathLength;
        }
        for (Map.Entry<Task, Double> entry : taskWeights.entrySet()) {
            entry.setValue(totalPathLength > 0 ? entry.getValue() / totalPathLength : 1.0 / tasks.size());
        }

        // At least one agent per task, while agents last
        List<Agent> unassignedAgents = new ArrayList<>(agents);
        for (Task task : tasks) {
            if (unassignedAgents.isEmpty()) break;
            Agent agent = unassignedAgents.remove(0);
            task.addAgent(agent);
            result.put(agent.getId(), task.getId());
        }

        // The rest go to the task with the greatest unmet share
        while (!unassignedAgents.isEmpty()) {
            Agent agent = unassignedAgents.remove(0);
            Task bestTask = null;
            double maxPriority = Double.NEGATIVE_INFINITY;
            for (Task task : tasks) {
                int proportionalAgents = (int) Math.ceil(taskWeights.get(task) * agents.size());
                double priority = proportionalAgents - task.getAgents().size();
                if (priority > maxPriority) {
                    maxPriority = priority;
                    bestTask = task;
                }
            }
            if (bestTask != null) {
                bestTask.addAgent(agent);
                result.put(agent.getId(), bestTask.getId());
            }
        }
        return result;
    }

    protected Map<String, String> runMaxSum(List<Agent> agents, List<Task> tasks) throws IndexOutOfBoundsException {
        MaxSum maxsum = new MaxSum();
        HashMap<Agent, Task> resultObjs = new HashMap<>(); // TEMP solution
        HashMap<String, String> result = new HashMap<>();

        for (Task task : tasks) {
            task.clearAgents();
        }

        System.out.println("Running maxsum");
        System.out.println(agents);
        System.out.println(tasks);

        //Make sure the assignments won't be modified if the agent is working
        ArrayList<Agent> workingAgents = new ArrayList<>();
        for (Agent agent : agents) {
            if (agent.getTask() != null && agent.isWorking()) {
                if (!tasks.contains(agent.getTask()) && agent.getTask().getAgents().size() >= agent.getTask().getGroup()) {
                    agent.setAllocatedTaskId(null);
                    agent.setWorking(false);
                    agent.setSearching(false);
                } else {
                    workingAgents.add(agent);
                    agent.getTask().addAgent(agent);
                    result.put(agent.getId(), agent.getTask().getId());
                    resultObjs.put(agent, agent.getTask());
                    if (agent.getTask().getAgents().size() >= agent.getTask().getGroup()) {
                        System.out.println("Removing task " + agent.getTask().getId() + " from tasks");
                        tasks.remove(agent.getTask());
                    }

                }
            } else {
                agent.setAllocatedTaskId(null);
                agent.setSearching(false);
                agent.setWorking(false);
            }
        }

        for (Agent agent : workingAgents) {
            agents.remove(agent);
        }

        //Build the factor graph
        List<Edge> graph = createGraph(agents, tasks);

        //Remove cycles to form a cycle-free graph using minimum spanning tree
        MultiMap tree = minimumSpanningTree(graph);

        Variable[] variables = new Variable[agents.size()];
        for (int i = 0; i < agents.size(); ++i) {
            Agent agent = agents.get(i);

            // one variable per agent
            variables[i] = new Variable(agent);

            /* Added by Jack */
            //Create Domain for this agent only including those tasks in the MST
            List<Task> validTasks = tree.get(agent);
            //List<Task> validTasks = tasks;
            //If agent does not exist in tree (manual allocation), set size to zero
            int domainSize = 0;
            if (validTasks != null) domainSize = validTasks.size();


            Domain.State[] domain = new Domain.State[domainSize + 1];
            for (int j = 0; j < domainSize; ++j) {
                domain[j] = new Domain.State(validTasks.get(j));
            }
            domain[domainSize] = new Domain.State(TASK_NONE);

            variables[i].addDomains(domain);
        }


        maxsum.addVariables(variables);


        Constraint[] constraints = new Constraint[tasks.size() + 1];
        EvaluationFunction func = new EvaluationFunction();

        for (int i = 0; i < tasks.size(); ++i) {

            constraints[i] = new Constraint(tasks.get(i), func);
        }

        constraints[tasks.size()] = new Constraint(TASK_NONE, func);

        maxsum.addConstraints(constraints);
        for (int i = 0; i < variables.length; ++i) {
            Agent agent = agents.get(i);

            if (tree.get(agent) != null) {
                for (Task t : tree.get(agent)) {
                    for (Constraint constraint : constraints) {
                        if ((Task) constraint.getTask() == t) {
                            variables[i].addConstraint(constraint);
                        }
                    }
                }
            }

        }
        for (Constraint constraint : constraints) {
            for (Variable var : variables) {
                if (var.getConstraints().contains(constraint)) {
                    constraint.addVariable(var);
                }
            }
        }

        for (Variable var : variables) {
            for (Domain.State dom : var.getDomains()) {
                //TODO Solve nullpointer exception
                var.getConstraints().get(0).getFunction().computeUtility(var, dom);
            }
        }

        //Compute the maxsum solution
        // Enough rounds for messages to cross the whole tree (a fixed 20 can be too few for a large swarm)
        maxsum.computeSolution(Math.max(20, agents.size() + tasks.size() + 1));
        Map<Variable, Domain.State> solution = maxsum.getSolution();

        Map<Agent, Task> picks = new LinkedHashMap<>();
        for (int i = 0; i < maxsum.getVariables().size(); ++i) {
            Variable var = maxsum.getVariables().get(i);
            Domain.State val = solution.get(var);
            if (val.getTask() != TASK_NONE) { // task is not none
                picks.put(var.getAgent(), val.getTask());
            }
        }

        // The spanning tree only joins each task to a few agents, so max-sum on its own can leave a task with no
        // agent while another agent sits idle (two tasks hanging off the same agent, say), and it can put two agents
        // on a one-agent task. Fix that up: take extra agents off over-full tasks, then give every task that still
        // needs agents the nearest idle ones.
        Map<Agent, Map<Task, Double>> distances = new HashMap<>();
        for (Edge edge : graph) {
            distances.computeIfAbsent(edge.getAgent(), a -> new HashMap<>()).put(edge.getTask(), edge.getWeight());
        }
        Map<Task, Integer> openSlots = new LinkedHashMap<>();
        for (Task task : tasks) {
            openSlots.put(task, Math.max(0, task.getGroup() - task.getAgents().size()));
        }
        // Same trade-off as max-sum's own utility: distance over priority, so a high-priority task (a requested
        // high-res scan has priority 100) is filled first when there are not enough agents for every task
        Map<Agent, Task> repaired = repairCoverage(picks, agents, openSlots,
                (a, t) -> distances.get(a).get(t) / (t.getPriority() + 1e-6));
        if (!repaired.equals(picks)) {
            LOGGER.info(String.format("%s; MSREP; Max-sum coverage repair; %d -> %d agents assigned;",
                    simulator.getState().getTime(), picks.size(), repaired.size()));
        }
        picks = repaired;

        for (Map.Entry<Agent, Task> pick : picks.entrySet()) {
            result.put(pick.getKey().getId(), pick.getValue().getId());
            resultObjs.put(pick.getKey(), pick.getValue());  // TEMP
        }

        for (Agent _agent : resultObjs.keySet()) { // TEMP
            if (_agent.getTask() != null) {
                _agent.getTask().clearAgents();
            }
        }
        return result;
    }

    /**
     * Makes an allocation cover as many tasks as the agents allow. Agents beyond a task's open slots are taken off
     * it (furthest first), then free agents fill the tasks that still have open slots, cheapest agent-task pair
     * first. Assignments that are already fine are kept as they are.
     * @param picks agent to task, as chosen by the allocator (agents with no task are absent)
     * @param agents every agent that may be allocated
     * @param openSlots how many more agents each task needs
     * @param cost cost of sending an agent to a task (for example its predicted path length)
     * @return the repaired allocation
     */
    static <A, T> Map<A, T> repairCoverage(Map<A, T> picks, List<A> agents, Map<T, Integer> openSlots,
                                          java.util.function.ToDoubleBiFunction<A, T> cost) {
        Map<A, T> out = new LinkedHashMap<>();
        Map<T, List<A>> byTask = new LinkedHashMap<>();
        for (Map.Entry<A, T> e : picks.entrySet()) {
            if (openSlots.containsKey(e.getValue())) {
                byTask.computeIfAbsent(e.getValue(), t -> new ArrayList<>()).add(e.getKey());
            }
        }
        Map<T, Integer> remaining = new LinkedHashMap<>(openSlots);
        for (Map.Entry<T, List<A>> e : byTask.entrySet()) {
            T task = e.getKey();
            List<A> onTask = e.getValue();
            onTask.sort(Comparator.comparingDouble(a -> cost.applyAsDouble(a, task)));
            int keep = Math.min(onTask.size(), remaining.get(task));
            for (int i = 0; i < keep; i++) out.put(onTask.get(i), task);
            remaining.put(task, remaining.get(task) - keep);
        }

        List<A> free = new ArrayList<>();
        for (A agent : agents) if (!out.containsKey(agent)) free.add(agent);
        List<Map.Entry<A, T>> pairs = new ArrayList<>();
        for (A agent : free) {
            for (Map.Entry<T, Integer> slot : remaining.entrySet()) {
                if (slot.getValue() > 0) pairs.add(new AbstractMap.SimpleEntry<>(agent, slot.getKey()));
            }
        }
        pairs.sort(Comparator.comparingDouble(p -> cost.applyAsDouble(p.getKey(), p.getValue())));
        for (Map.Entry<A, T> pair : pairs) {
            if (!out.containsKey(pair.getKey()) && remaining.get(pair.getValue()) > 0) {
                out.put(pair.getKey(), pair.getValue());
                remaining.merge(pair.getValue(), -1, Integer::sum);
            }
        }
        return out;
    }

    //TODO Alternative allocation algorithm - unused - to remove?
    private Map<String, String> runNoMaxSum(double time, List<Agent> agents, List<Task> tasks,
                                            Map<Agent, Task> assignment) {
        /* Added by Yuai */
        Map<String, String> result = new HashMap<>();
        HashMap<Agent, Task> resultObjs = new HashMap<>(); // TEMP solution
        EvaluationFunction function = new EvaluationFunction();

        List<String> taskIDs = new ArrayList<>();
        Map<Task, Integer> taskIDsB = new HashMap<>();
        List<Agent> agentRef = new ArrayList<>();

        for (Task task : tasks) {
            task.clearAgents();
        }


        for (Task t : tasks) {
            taskIDs.add(t.getId());
            taskIDsB.put(t, 0);
        }
        for (Agent a : agents) {
            agentRef.add(a);
        }

        //make sure the fixed assignments won't be modified
        for (Agent agent : assignment.keySet()) {
            Task task = assignment.get(agent);
            result.put(agent.getId(), task.getId());
            resultObjs.put(agent, task);
            agentRef.remove(agent);
            task.addAgent(agent);
            taskIDsB.put(task, taskIDsB.get(task) + 1);
        }

        ArrayList<Agent> workingAgents = new ArrayList<>();
        for (Agent agent : agents) {
            if (agent.getTask() != null && agent.isWorking()) {
                if (!tasks.contains(agent.getTask())) {
                    agent.setAllocatedTaskId(null);
                    agent.setSearching(false);
                    agent.setWorking(false);
                } else {
                    workingAgents.add(agent);
                    taskIDsB.put(agent.getTask(), taskIDsB.get(agent.getTask()) + 1);
                    agent.getTask().addAgent(agent);
                }

            } else {
                agent.setAllocatedTaskId(null);
                agent.setSearching(false);
                agent.setWorking(false);
            }
        }

        for (Agent agent : workingAgents) {
            agentRef.remove(agent);
        }
        /* end Yuai */

        //TODO REF 1.3.2 put no-assignment allocation to result
		/*
		if (oldresult != null) {
			for(Agent agent :agents){
				String agentId = agent.getId();
				if (! result.containsKey(agentId)) {
					Task task = null;
					for (Task t : tasks) {
							if (t.getId().equals(oldresult.get(agentId))) {
								task = tasks.get(tasks.indexOf(t)); // get the tasks
							}
						}
						if (task != null && agent.getMode()!=Agent.TELEOP) {
							//setAgentTask4Region(task, agent);
							//agent.setTask(task);
							result.put(agentId, task.getId());
							resultObjs.put(agent, task);
							taskIDsB.put(task,taskIDsB.get(task) + 1);
						}
				}
			}
		}
		*/

        //TODO REF 1.3.2 put no-assignment allocation to result
        /* Added by Yuai */

        //First-price Auction
        for (Task task : taskIDsB.keySet()) {
            while (taskIDsB.get(task) < task.getGroup()) {
                if (agentRef.size() <= 0) {
                    break;
                }
                Agent maxAgent = agentRef.get(0);
                double maxVal = function.computeUtility(maxAgent, task);
                for (Agent agent : agentRef) {
                    double val = function.computeUtility(agent, task);
                    if (val > maxVal) {
                        maxAgent = agent;
                        maxVal = val;
                    }
                }
                agentRef.remove(maxAgent);
                result.put(maxAgent.getId(), task.getId());
                resultObjs.put(maxAgent, task);
                taskIDsB.put(task, taskIDsB.get(task) + 1);
                task.addAgent(maxAgent);
            }
        }

//		System.out.println("YOLO" + result);
        //TODO REF setup
        for (Map.Entry<Agent, Task> ent : resultObjs.entrySet()) {
            if (ent.getKey() != null && ent.getValue() != null) {
                ent.getKey().setAllocatedTaskId(ent.getValue().getId());
            }
        }
        /* End Yuai */

        //System.out.println(result);
        return result;
    }


    /* Added by Jack */
    /**
     * Every agent-task edge, weighted by the agent's predicted path length to the task.
     * (This used to be a map keyed by distance, so two edges with the same length overwrote each other and
     * some agent-task pairs silently disappeared from the graph.)
     */
    private List<Edge> createGraph(List<Agent> agents, List<Task> tasks) {
        List<Edge> result = new ArrayList<>();
        for (Agent agent : agents) {
            for (Task task : tasks) {
                double distance = agent.predictPathLength(agent.getCoordinate(), task.getCoordinate(), agent.getSpeed());
                result.add(new Edge(agent, task, distance));
            }
        }
        return result;
    }

    /**
     * Kruskal's minimum spanning tree over the agent-task graph, with union-find. Max-sum is exact on a tree, and
     * the tree keeps each task's factor small enough to enumerate. Returns, for each agent, the tasks it is joined to.
     */
    static MultiMap minimumSpanningTree(List<Edge> graph) {
        MultiMap result = new MultiMap();
        List<Edge> sorted = new ArrayList<>(graph);
        sorted.sort(Comparator.comparingDouble(Edge::getWeight));
        Map<Object, Object> parent = new IdentityHashMap<>();
        for (Edge edge : sorted) {
            Object rootA = findRoot(parent, edge.getAgent());
            Object rootT = findRoot(parent, edge.getTask());
            if (rootA != rootT) {
                parent.put(rootA, rootT);
                result.put(edge.getAgent(), edge.getTask());
            }
        }
        return result;
    }

    private static Object findRoot(Map<Object, Object> parent, Object node) {
        Object root = node;
        while (parent.containsKey(root)) root = parent.get(root);
        while (node != root) {  // path compression
            Object next = parent.get(node);
            parent.put(node, root);
            node = next;
        }
        return root;
    }

    /**
     * Checks whether there is an allocation for each agent (exept hub)
     * @return
     */
    public boolean isSaturated() {
        // Add 1 to account for hub
        return (simulator.getState().getTempAllocation().size() + 1 == simulator.getState().getAgents().size());
    }

    public void clearAllAgents() {
        for (Agent a : simulator.getState().getAgents()) {
            if (a.getTask() != null && !(a.getTask() instanceof DeepScanTask)) {
                a.getTask().clearAgents();
                a.setAllocatedTaskId(null);
                a.stop();
            }
        }
    }

    private Agent getClosestAgentTo(Task t) {
        double closest = 999999;
        Agent closestAgent = null;
        for (Agent a : simulator.getState().getAgents()) {
            double thisDist = a.getCoordinate().getDistance(t.getCoordinate());
            if (thisDist < closest && !(a instanceof AgentHub)) {
                closest = thisDist;
                closestAgent = a;
            }
        }
        return closestAgent;
    }

    /**
     * Dynamically makes the nearest agent do this task
     * @param t
     */
    public void dynamicReassignForScan(Task t) {
        LOGGER.info(String.format("%s; DYNRS; Dynamically reassigning agents to work scans;", Simulator.instance.getState().getTime()));
        if (isSaturated()) {
            Agent a = getClosestAgentTo(t);
            if (a.getTask() != null) {
                a.getTask().clearAgents();
            }
            a.getAgentTeam().clear();
            a.setAllocatedTaskId(null);
            a.setWorking(false);
            a.stop();
        }
        runAutoAllocation();
        confirmAllocation(simulator.getState().getTempAllocation());
    }

    /**
     * Basically just runs the allocator again
     */
    public void dynamicReassignForScan() {
        LOGGER.info(String.format("%s; DYNRS; Dynamically reassigning agents to work scans;", Simulator.instance.getState().getTime()));
        runAutoAllocation();
        confirmAllocation(simulator.getState().getTempAllocation());
    }

    /**
     * Clears agent values
     * Unused currently
     */
    public void clearAgents() {
        for (Agent a : simulator.getState().getAgents()) {
            if (!(a instanceof Hub)) {
                a.setAllocatedTaskId(null);
                a.stop();
                a.setWorking(false);
                a.setRoute(new ArrayList<>());
                if (a instanceof AgentVirtual av) {
                    av.stopGoingHome();
                }
            }
        }
    }

    /**
     * Assigns the nearest task that is not being done by any other agent
     * @param agent
     * @return
     */
    public boolean dynamicAssignNearest(Agent agent) {
        return dynamicAssignNearest(agent, false);
    }

    /**
     * As {@link #dynamicAssignNearest(Agent)}; with overlap, tasks already being done are also considered
     * (used by PFM missions to back up an existing task).
     */
    public boolean dynamicAssignNearest(Agent agent, boolean overlap) {
        double nearestDist = 99999999;
        Task nearestTask = null;
        for (Task t : simulator.getState().getTasks()) {
            if (overlap || t.getAgents().isEmpty()) {
                double thisDist = t.getCoordinate().getDistance(agent.getCoordinate());
                if (thisDist < nearestDist) {
                    nearestTask = t;
                    nearestDist = thisDist;
                }
            }
        }
        if (nearestTask != null) {
            putInTempAllocation(agent.getId(), nearestTask.getId());
            confirmAllocation(simulator.getState().getTempAllocation());
            return true;
        }
        return false;
    }

    /**
     * Assigns a random task that is not being done by any other agent
     * @param agent
     * @return
     */
    public boolean dynamicAssignRandom(Agent agent) {
        List<Task> possibles = new ArrayList<>();
        // Add all empty tasks to the possibles array
        simulator.getState().getTasks().forEach(t -> {if (t.getAgents().isEmpty()) {possibles.add(t);}});
        if (!possibles.isEmpty()) {
            int index = simulator.getRandom().nextInt(possibles.size());
            putInTempAllocation(agent.getId(), possibles.get(index).getId());
            confirmAllocation(simulator.getState().getTempAllocation());
            return true;
        }
        return false;
    }

    /**
     * Used for dynamic (ad hoc) assignment processes from the hub outwards. E.g in a package delivery configuration
     * Depending on the options for the scenario, there are a few methods for this, called by this one
     * @param agent
     */
    public void dynamicAssign(Agent agent) {
        dynamicAssign(agent, false);
    }

    public void dynamicAssign(Agent agent, boolean overlap) {
        List<AgentVirtual> homingAgents = new ArrayList<>();
        simulator.getState().getAgents().forEach(a -> {
            if (a instanceof AgentVirtual av && ((av.isGoingHome() || av.isStopped()) || (agent != null && agent.equals(av))) && !(a instanceof Hub)) {
                homingAgents.add(av);
            }
        });

        if (simulator.getState().getAllocationMethod().equals("bestfirst")) {
            dynamicAssignNearest(agent, overlap);
        } else if (simulator.getState().getAllocationMethod().equals("maxsum")) {
            List<Agent> readyAgents = new ArrayList<>();
            for (Agent a : simulator.getState().getAgents()) {
                if (a instanceof AgentVirtual av && !(a instanceof Hub)) {
                    if ( !av.isTimedOut() && (
                       (!av.isAlive() && (!av.isGoingHome() || av.isHome()))
                    || (av.getCoordinate().getDistance(simulator.getState().getHubLocation()) < 500)
                    || (av.isStopped() && av.getCoordinate().getDistance(simulator.getState().getHubLocation()) < 500)) ) {
                        readyAgents.add(a);
                    }
                }
            }

            List<Task> availableTasks = new ArrayList<>(simulator.getState().getTasks());
            availableTasks.removeIf(t -> !t.getAgents().isEmpty());

            Map<String, String> alloc = compute(readyAgents, availableTasks, false);
            if (alloc != null) {
                alloc.forEach(this::putInTempAllocation);
                confirmAllocation(simulator.getState().getTempAllocation());

                readyAgents.forEach(a -> {
                    if (!alloc.containsKey(a.getId()) && a.getTask() == null) {
                        dynamicAssignNearest(a);
                        homingAgents.add((AgentVirtual) a);
                    }
                });
            }
        } else {
            dynamicAssignRandom(agent);
        }

        homingAgents.forEach(a -> {
            try {
                a.prependToRoute(simulator.getState().getHubLocation());
                a.setGoingHome(true);
            } catch (Exception e) {
                System.out.println("Caught exception. This should be due to agent failure during reassignment?");
            }
        });
    }

    public void dynamicRandomAssignSubgroup(List<Agent> agents, List<Task> tasks) {
        //System.out.println("Was fed:");
        //System.out.println(agents);
        //System.out.println(tasks);
        Map<String, String> result = randomCompute(agents, tasks, false);
        List<String> groupIds = result.keySet().stream().toList();
        result.forEach((k, v) -> {
            //simulator.getState().getAgent(k).setAllocatedTaskId(v);
            //simulator.getState().getAgent(k).setTempRoute(Collections.singletonList(simulator.getState().getTask(v).getCoordinate()));
            putInTempAllocation(k, v);
            //System.out.println(k + " -> " + v);
            simulator.getState().getAgent(k).setAgentTeam(new ArrayList<>(groupIds));

        });
        //result.entrySet().stream().map(AgentVirtual::getId).collect(Collectors.toList());

        new ArrayList<>(result.keySet());
    }

    // ---- Allocation lens (heatmapUI "lens") ----

    /** Previous task and queue of each agent moved by assignTeamToTaskGroup, newest last, for undo. */
    private final Deque<Map<String, List<String>>> teamAllocationUndo = new ArrayDeque<>();

    private static void clearQueue(Agent agent) {
        agent.getQueuedTasks().clear();
        if (agent instanceof AgentVirtual av) av.clearCoordQueue();
    }

    private static void queueTask(Agent agent, Task task) {
        if (agent instanceof AgentVirtual av) av.addTaskToQueue(task);
        else agent.getQueuedTasks().add(task);
    }

    /**
     * Send a team to a mission (a task group, or any list of tasks; an empty list releases the team). The team first takes the group's tasks that no other agent covers (nearest pair
     * first). Tasks it can't cover yet are queued on its nearest drone; drones with nothing to do help on their
     * nearest task. The change is confirmed immediately, and can be undone with undoTeamAllocation().
     */
    public synchronized void assignTeamToTasks(List<Agent> team, List<Task> tasks, String label) {
        Map<String, String> temp = new HashMap<>(simulator.getState().getAllocation());
        Map<String, List<String>> before = new LinkedHashMap<>();
        Set<String> teamIds = new HashSet<>();
        for (Agent a : team) {
            List<String> prev = new ArrayList<>();
            prev.add(temp.getOrDefault(a.getId(), ""));
            a.getQueuedTasks().stream().filter(Objects::nonNull).forEach(t -> prev.add(t.getId()));
            before.put(a.getId(), prev);
            teamIds.add(a.getId());
            temp.remove(a.getId());
            clearQueue(a);
        }
        simulator.getState().setTempAllocation(temp);

        // Free slots: tasks still needing agents once other teams' agents are counted
        List<Task> slots = new ArrayList<>();
        for (Task t : tasks) {
            long others = temp.entrySet().stream().filter(e -> e.getValue().equals(t.getId()) && !teamIds.contains(e.getKey())).count();
            for (long i = others; i < Math.max(1, t.getGroup()); i++) slots.add(t);
        }
        List<Agent> pool = new ArrayList<>(team);
        List<String> pairs = new ArrayList<>();
        while (!slots.isEmpty() && !pool.isEmpty()) {
            Agent bestA = null; Task bestT = null; double best = Double.MAX_VALUE;
            for (Agent a : pool) for (Task t : slots) {
                double d = a.getCoordinate().getDistance(t.getCoordinate());
                if (d < best) { best = d; bestA = a; bestT = t; }
            }
            putInTempAllocation(bestA.getId(), bestT.getId(), false);
            pairs.add(bestA.getId() + "=" + bestT.getId());
            pool.remove(bestA);
            slots.remove(bestT);
        }
        // More tasks than drones: queue the rest on the nearest drone of the team
        for (Task t : new LinkedHashSet<>(slots)) {
            team.stream().min(Comparator.comparingDouble(a -> a.getCoordinate().getDistance(t.getCoordinate())))
                    .ifPresent(a -> { queueTask(a, t); pairs.add(a.getId() + "+" + t.getId()); });
        }
        // More drones than tasks: spare drones help, on the least-helped task first, then the nearest
        for (Agent a : pool) {
            Map<String, String> now = simulator.getState().getTempAllocation();
            tasks.stream().min(Comparator.<Task>comparingLong(t -> now.values().stream().filter(v -> v.equals(t.getId())).count())
                            .thenComparingDouble(t -> a.getCoordinate().getDistance(t.getCoordinate())))
                    .ifPresent(t -> { putInTempAllocation(a.getId(), t.getId(), false); pairs.add(a.getId() + "=" + t.getId()); });
        }
        confirmAllocation(simulator.getState().getTempAllocation());
        teamAllocationUndo.addLast(before);
        while (teamAllocationUndo.size() > 20) teamAllocationUndo.removeFirst();
        LOGGER.info(String.format("%s; TMAL; Team sent to mission (agents, mission, pairs); %s; %s; %s",
                simulator.getState().getTime(), String.join(",", teamIds), label, String.join(",", pairs)));
    }

    /** Undo the latest assignTeamToTaskGroup: the moved agents go back to their previous task and queue. */
    public synchronized boolean undoTeamAllocation() {
        Map<String, List<String>> before = teamAllocationUndo.pollLast();
        if (before == null) return false;
        Map<String, String> temp = new HashMap<>(simulator.getState().getAllocation());
        simulator.getState().setTempAllocation(temp);
        for (Map.Entry<String, List<String>> e : before.entrySet()) {
            Agent a = simulator.getState().getAgent(e.getKey());
            if (a == null) continue;
            temp.remove(a.getId());
            clearQueue(a);
            List<String> prev = e.getValue();
            Task t = prev.get(0).isEmpty() ? null : simulator.getState().getTask(prev.get(0));
            if (t != null) putInTempAllocation(a.getId(), t.getId(), false);
            for (String q : prev.subList(1, prev.size())) {
                Task qt = simulator.getState().getTask(q);
                if (qt != null) queueTask(a, qt);
            }
        }
        confirmAllocation(simulator.getState().getTempAllocation());
        LOGGER.info(String.format("%s; TMUN; Undid team allocation (agents); %s",
                simulator.getState().getTime(), String.join(",", before.keySet())));
        return true;
    }

    public void clearTeamAllocationUndo() {
        teamAllocationUndo.clear();
    }

    /**
     * Resets log to a new filename
     * @param fileHandler
     */
    public void resetLogger(FileHandler fileHandler) {
        LOGGER.addHandler(fileHandler);
    }

    //Inner class to provide generic pair of Agent-Task
    static class Edge {

        private final Agent agent;
        private final Task task;
        private final double weight;

        public Edge(Agent agent, Task task, double weight) {
            this.agent = agent;
            this.task = task;
            this.weight = weight;
        }

        public double getWeight() {
            return this.weight;
        }

        public Agent getAgent() {
            return this.agent;
        }

        public Task getTask() {
            return this.task;
        }
    }

    public static class MultiMap extends HashMap<Agent, List<Task>> {

        private static final long serialVersionUID = 1L;

        public void put(Agent key, Task value) {
            List<Task> current = get(key);
            if (current == null) {
                current = new ArrayList<>();
                super.put(key, current);
            }
            current.add(value);
        }

        boolean containsEntry(Agent agent, Task task) {
            for (Map.Entry<Agent, List<Task>> entry : super.entrySet()) {
                if (entry.getKey() == agent && entry.getValue().contains(task)) return true;
            }
            return false;
        }

        public int getSize() {
            int size = 0;

            for (Agent a : super.keySet()) {
                size += super.get(a).size();
            }
            return size;
        }
    }

}
