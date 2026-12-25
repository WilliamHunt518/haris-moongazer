#pragma once

#include "Attitude.h"
#include "CoreMinimal.h"
#include "GameFramework/Actor.h"
#include "Helicopter.h"
#include "Vehicle.generated.h"

class UStaticMeshComponent;

/**
 * A drone, truck or boat, that glides to where HARIS last had it. The actor itself stays level: what leans is the body under it,
 * as FAttitude says.
 */
UCLASS()
class AVehicle : public AActor
{
	GENERATED_BODY()

public:
	AVehicle();
	virtual void Tick(float DeltaSeconds) override;

	/** As often as one likes: it is built anew only when it becomes something else. Model is `model` in docs/companion.md. */
	void Shape(const FString& Kind, const FString& Model = FString());
	void MoveTo(const FVector& Where, double Yaw);

	/** Flies beside the one that somebody flies by hand: a small light on its back shows it. */
	void SetWingman(bool bIs);
	bool IsWingman() const { return Marker && Marker->IsVisible(); }

	/** The lights at the ends of a drone's arms: red on its left, green on its right and white behind, on when it is dark. */
	void SetNight(bool bNight);
	bool IsNight() const { return bDark; }

	/** A searchlight under a drone, this many degrees below level, the way it points; 0 for off. */
	void SetSearchlight(double Down);

	FVector Going() const { return Pace; }       // centimetres a second
	double Swinging() const { return Swing; }    // degrees a second, clockwise
	FRotator Lean() const { return Attitude.Lean(); }
	FAttitude::EKind Kind() const { return What; }

private:
	/** In metres from the middle of the drone, or for the others from the ground under it; X is forwards and Y to the right. */
	UStaticMeshComponent* Part(const TCHAR* Shape, const FVector& At, const FVector& Metres, const FLinearColor& Colour, const FRotator& Turn = FRotator::ZeroRotator);
	UStaticMeshComponent* Rod(const FVector& From, const FVector& To, double Thick, const FLinearColor& Colour);

	UPROPERTY()
	TObjectPtr<USceneComponent> Body;

	UPROPERTY()
	TArray<TObjectPtr<UStaticMeshComponent>> Blades; // of a drone: the rotors, two of which turn the other way
	Helicopter::FTurning Rotors;                     // of a helicopter; the parts belong to this actor

	UPROPERTY()
	TArray<TObjectPtr<USceneComponent>> Lights;      // for the night
	UPROPERTY()
	TObjectPtr<class USpotLightComponent> Searchlight;
	UPROPERTY()
	TObjectPtr<UStaticMeshComponent> Marker;

	FString Built;      // what it is now
	bool bDark = false;
	FAttitude Attitude;
	FAttitude::EKind What = FAttitude::Ground;
	FVector Pace = FVector::ZeroVector;
	double Swing = 0;
	FVector Goal = FVector::ZeroVector;
	double GoalYaw = 0;
	double Usual = 0;   // how far it goes from one news to the next, in centimetres
	double Speed = 0;   // centimetres a second, and degrees a second, until the next news
	double Turning = 0;
	bool bPlaced = false;
};
