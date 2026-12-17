package maxsum;


import maxsum.Domain.State;
import maxsum.Maximizer.MultiKeyMap;
import server.model.agents.Agent;
import server.model.task.Task;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * @author Yuai Liu
 * 
 */

//This is used to evaluate allocations
public class EvaluationFunction{
	
	private static final double TOO_MANY = -10000.0, TOO_FEW = -1000.0;

	protected MultiKeyMap<Variable, State, Double> utilityTable;

	public EvaluationFunction(){
		utilityTable = new MultiKeyMap<Variable, State, Double>();
	}


	//Calulate the energy needed for a agent to perform a task
	public double checkEnergyConsume(Agent agent, Task task) {

		Double energy = 0.0;
		if (task.getId().equals("none")) {	
            return energy;
       	} else {
			energy = agent.getEnergyConsumption(agent.getCoordinate(), task.getCoordinate());
       	}
       	//System.out.println("Check Energy Consume for "+ agent.getId() + " and " + task.getId());
		
		return energy;
		
		
	}

	//Evaluate a given pair (agent -> task)
	public Double computeUtility(Variable var, State dom){
		double score = 0.0;


		Agent agent = var.getAgent();
		Task task  = dom.getTask();
		
        if (task.getId().equals("none")) {	
            return 0.0;
       	}

		if(utilityTable.get(var, dom) == null){

			double energy = this.checkEnergyConsume(agent, task);

			//Higher power consumption gives lower score
			//Higher task priority gives higher score

			/* Todo: Add more aspects avchieve more complicated evaluation */
			score = ((-1.0)*energy)/(task.getPriority()+1e-6);

			//The maxsum algrithem iterates many times to find the allocation solution.
			//In order to enhance the efficiency, each assignemtn will only be evaluated once 
			//then the score is recorded.
			utilityTable.put(var, dom, score);
		}
		else{

			//Directly read the record if the assignemtn has been evaluated before.
			score = utilityTable.get(var, dom);
		}

		return score;
	}


	//Compute total utility for a given allocation plan
	//The total utility of an allocation plan is the sum of the utilities of each assignment 
	public Double computeUtilities(List<Variable> vars,  List<State> doms){

		Double totalScore = 0.0;
		
		for (int i = 0; i < vars.size(); i++){
			totalScore += computeUtility(vars.get(i), doms.get(i));	
		}

		return totalScore;
	}


	//Evaluate the utiity that a task node can provide in a given allocation plan. 
	public Double evaluate(Constraint constraint, 
			Map<Variable, Domain.State> solution) {

	    
		ArrayList<Variable> vars = new ArrayList<Variable>();
		ArrayList<State> domains = new ArrayList<State>();

		Task task = constraint.getTask();

		if(task.getId().equals("none")){
			return 0.0;
		}

		for (Variable var : solution.keySet()) {
			Domain.State s = solution.get(var);
			Task t = s.getTask();
			
			if (t == task) {
				vars.add(var);
				domains.add(s);
			}
		}

		double value = 0.0;
		if ((vars.size()+task.getAgents().size()) > task.getGroup()) {	
			value = TOO_MANY;
		} else if ((vars.size()+task.getAgents().size())!= task.getGroup()) {
			value = TOO_FEW;

		} else {
			value = computeUtilities(vars, domains);
		}

		/*
		System.out.print(task.getId() + ": ");

		for(Variable var : vars){
			System.out.print(((Agent)var.getId()).toString() + ", ");
		}
		System.out.println(value);
		*/
		return value;

	}


	/**
	 * Same result as Maximizer.computeMaxValue, without trying every combination: the best value of this task's utility
	 * plus the others' messages, given var's choice. Each of the others either picks this task or its best alternative,
	 * so for each number of agents on the task the best ones are those that gain most from picking it.
	 */
	double maxOverOthers(Constraint constraint, List<Variable> others, MultiKeyMap<Variable, State, Double> values,
			Variable var, State dom) {
		Task task = constraint.getTask();
		boolean self = dom.getTask() == task;
		int present = task.getAgents().size() + (self ? 1 : 0);

		double base = 0.0;                              // everyone on their best alternative
		List<Double> gains = new ArrayList<>();         // from picking this task instead
		List<Double> gainsWithUtility = new ArrayList<>();
		for (Variable v : others) {
			double alternative = Double.NEGATIVE_INFINITY, pick = 0.0, utility = 0.0;
			for (State d : v.getDomains()) {
				Double message = values.get(v, d);
				double m = message == null ? 0.0 : message;
				if (d.getTask() == task) {
					pick = m;
					utility = computeUtility(v, d);
				} else {
					alternative = Math.max(alternative, m);
				}
			}
			base += alternative;
			gains.add(pick - alternative);
			gainsWithUtility.add(pick + utility - alternative);
		}
		gains.sort(Collections.reverseOrder());
		gainsWithUtility.sort(Collections.reverseOrder());

		double best = Double.NEGATIVE_INFINITY, sum = 0.0, sumWithUtility = 0.0;
		for (int picked = 0; picked <= others.size(); picked++) {
			if (picked > 0) {
				sum += gains.get(picked - 1);
				sumWithUtility += gainsWithUtility.get(picked - 1);
			}
			int total = present + picked;
			double value = total > task.getGroup() ? TOO_MANY + sum
					: total < task.getGroup() ? TOO_FEW + sum
					: sumWithUtility + (self ? computeUtility(var, dom) : 0.0);
			best = Math.max(best, base + value);
		}
		return best;
	}


	//Compute utilty for given pair (agent -> task)
	public Double computeUtility(Agent agent, Task task){
		double score = 0.0;
		
        if (task.getId().equals("none")) {	
            return 0.0;
       	}

		double energy = this.checkEnergyConsume(agent, task);
		score = ((-1.0)*energy)/(task.getPriority()+1e-6);



		return score;
	}

}